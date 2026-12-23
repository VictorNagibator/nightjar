package dev.nightjar.notification;

import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import dev.nightjar.incident.IncidentEvent;
import dev.nightjar.monitor.MonitorEvent;
import dev.nightjar.monitor.MonitorInfo;
import dev.nightjar.monitor.TlsCertificate;
import dev.nightjar.user.UserEmails;
import dev.nightjar.user.UserTimeZones;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Alerts are stored in the transaction that changes the incident or monitor they are
 * about and sent later, so an alert exists exactly when its cause does, whatever happens
 * to Telegram, the mail server or a webhook.
 */
@Component
class Outbox {

	/** Must exceed the time one message can take, or it would be sent twice. */
	private static final Duration LEASE = Duration.ofMinutes(1);

	/** Far beyond the day after which delivery is given up. */
	private static final Duration RETENTION = Duration.ofDays(30);

	/** In the owner's zone, named: "2026-12-06 14:03:05 (Asia/Novosibirsk)". */
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss '('VV')'");

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final JdbcClient jdbc;

	private final UserTimeZones timeZones;

	private final UserEmails emails;

	private final Clock clock;

	Outbox(JdbcClient jdbc, UserTimeZones timeZones, UserEmails emails, Clock clock) {
		this.jdbc = jdbc;
		this.timeZones = timeZones;
		this.emails = emails;
		this.clock = clock;
	}

	/** Writes the alert for every channel that its user turned on. */
	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	public void on(IncidentEvent event) {
		MonitorInfo monitor = event.monitor();
		Map<String, Object> payload = new LinkedHashMap<>();
		String type;
		String message;
		switch (event) {
			case IncidentEvent.Opened opened -> {
				type = "DOWN";
				message = """
						%s is down
						%s
						Reason: %s
						Since: %s""".formatted(monitor.name(), monitor.url(), opened.cause(),
						TIME.withZone(timeZones.of(monitor.userId())).format(opened.startedAt()));
				payload.put("startedAt", opened.startedAt().toString());
				payload.put("cause", opened.cause());
			}
			case IncidentEvent.Recovered recovered -> {
				type = "RECOVERED";
				Duration downtime = Duration.between(recovered.startedAt(), recovered.resolvedAt());
				message = """
						%s is up again
						%s
						Downtime: %s""".formatted(monitor.name(), monitor.url(), format(downtime));
				payload.put("startedAt", recovered.startedAt().toString());
				payload.put("resolvedAt", recovered.resolvedAt().toString());
				payload.put("downtimeSeconds", downtime.toSeconds());
			}
		}
		write(monitor, event.incidentId(), type, (type.equals("DOWN") ? "🔴 " : "🟢 "), message, payload);
	}

	/** Warns the owner that the certificate their site depends on is about to expire. */
	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	public void on(MonitorEvent.CertificateExpiring event) {
		MonitorInfo monitor = event.monitor();
		TlsCertificate certificate = event.certificate();
		Duration left = Duration.between(event.seenAt(), certificate.expiresAt());
		String message = """
				%s: TLS certificate expires %s
				%s
				Host: %s
				Expires: %s""".formatted(monitor.name(), inDays(left), monitor.url(), certificate.host(),
				TIME.withZone(timeZones.of(monitor.userId())).format(certificate.expiresAt()));
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("certificate", Map.of("host", certificate.host(), "expiresAt",
				certificate.expiresAt().toString()));
		details.put("daysLeft", Math.max(0, left.toDays()));
		write(monitor, null, "CERTIFICATE", "🟠 ", message, details);
	}

	/** "in 13 days", counting whole days only, or "within a day". */
	static String inDays(Duration left) {
		long days = left.toDays();
		if (days < 1) {
			return "within a day";
		}
		return (days == 1) ? "in 1 day" : "in " + days + " days";
	}

	/**
	 * Writes the alert for each channel, in the form that the channel takes.
	 * @param incidentId the incident the alert is about, if any: alerts about one incident
	 * are sent in order
	 * @param details the fields of the webhook's JSON that follow the monitor
	 */
	private void write(MonitorInfo monitor, Long incidentId, String type, String emoji, String message,
			Map<String, Object> details) {
		add(monitor, incidentId, Channel.TELEGRAM, type, emoji + message);
		if (emails.enabled()) {
			add(monitor, incidentId, Channel.EMAIL, type, message);
		}
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("event", WebhookSender.event(type));
		if (incidentId != null) {
			body.put("incidentId", incidentId);
		}
		body.put("monitor", Map.of("id", monitor.id(), "name", monitor.name(), "url", monitor.url()));
		body.putAll(details);
		body.put("text", message);
		add(monitor, incidentId, Channel.WEBHOOK, type, JSON.writeValueAsString(body));
	}

	/**
	 * Only for users who have turned the channel on: they should not get old alerts once
	 * they do.
	 */
	private void add(MonitorInfo monitor, Long incidentId, Channel channel, String type, String text) {
		String settings = switch (channel) {
			case TELEGRAM -> "telegram_links";
			case EMAIL -> "email_alerts";
			case WEBHOOK -> "webhooks";
		};
		OffsetDateTime now = now();
		jdbc.sql("""
				INSERT INTO notification_outbox
				    (user_id, monitor_id, incident_id, channel, type, text, next_attempt_at, created_at)
				SELECT user_id, :monitor, :incident, :channel, :type, :text, :now, :now FROM %s WHERE user_id = :user
				""".formatted(settings))
			.param("monitor", monitor.id())
			.param("incident", incidentId, Types.BIGINT)
			.param("channel", channel.name())
			.param("type", type)
			.param("text", text)
			.param("now", now)
			.param("user", monitor.userId())
			.update();
	}

	/**
	 * Takes the channel's next due message and hides it from other senders for the
	 * duration of the lease. Never overtakes an earlier message about the same incident on
	 * the same channel; messages about no incident wait for none.
	 */
	@Transactional
	public Optional<Delivery> claim(Channel channel) {
		return claimFor(channel, null);
	}

	/** The same for the alerts of one user. */
	@Transactional
	public Optional<Delivery> claim(Channel channel, long userId) {
		return claimFor(channel, userId);
	}

	/**
	 * Those with a message that {@link #claim} would take, the longest waiting first. One
	 * that waits for an earlier message does not count: such users would come first every
	 * time and take the places of those who can be served.
	 */
	@Transactional(readOnly = true)
	public List<Long> usersWithDue(Channel channel) {
		return jdbc.sql("""
				SELECT o.user_id FROM notification_outbox o
				WHERE o.status = 'PENDING' AND o.channel = :channel AND o.next_attempt_at <= :now
				  AND NOT EXISTS (
				      SELECT 1 FROM notification_outbox earlier
				      WHERE earlier.incident_id = o.incident_id AND earlier.channel = o.channel
				        AND earlier.id < o.id AND earlier.status = 'PENDING')
				GROUP BY o.user_id
				ORDER BY min(o.next_attempt_at)
				""").param("channel", channel.name()).param("now", now()).query(Long.class).list();
	}

	private Optional<Delivery> claimFor(Channel channel, Long userId) {
		return jdbc.sql("""
				WITH due AS MATERIALIZED (
				    SELECT o.id FROM notification_outbox o
				    WHERE o.status = 'PENDING' AND o.channel = :channel AND o.next_attempt_at <= :now
				      AND (:user::bigint IS NULL OR o.user_id = :user)
				      AND NOT EXISTS (
				          SELECT 1 FROM notification_outbox earlier
				          WHERE earlier.incident_id = o.incident_id AND earlier.channel = o.channel
				            AND earlier.id < o.id AND earlier.status = 'PENDING')
				    ORDER BY o.next_attempt_at, o.id
				    LIMIT 1
				    FOR UPDATE OF o SKIP LOCKED
				)
				UPDATE notification_outbox o
				SET attempts = o.attempts + 1, next_attempt_at = :leaseEnd
				FROM due
				WHERE o.id = due.id
				RETURNING o.id, o.user_id, o.type, o.text, o.attempts, o.created_at
				""")
			.param("channel", channel.name())
			.param("user", userId, Types.BIGINT)
			.param("now", now())
			.param("leaseEnd", now().plus(LEASE))
			.query((rs, _) -> new Delivery(rs.getLong("id"), channel, rs.getLong("user_id"), rs.getString("type"),
					rs.getString("text"), rs.getInt("attempts"),
					rs.getObject("created_at", OffsetDateTime.class).toInstant()))
			.optional();
	}

	@Transactional
	public void markSent(long id) {
		jdbc.sql("UPDATE notification_outbox SET status = 'SENT', sent_at = ?, last_error = NULL WHERE id = ?")
			.params(now(), id)
			.update();
	}

	@Transactional
	public void markFailed(long id, String error) {
		jdbc.sql("UPDATE notification_outbox SET status = 'FAILED', last_error = ? WHERE id = ?")
			.params(error, id)
			.update();
	}

	/** Ends delivery of an alert that waited too long, keeping the error of its last attempt if any. */
	@Transactional
	public void giveUp(long id, String reason) {
		jdbc.sql("UPDATE notification_outbox SET status = 'FAILED', last_error = COALESCE(last_error, ?) WHERE id = ?")
			.params(reason, id)
			.update();
	}

	@Transactional
	public void retryAt(long id, Instant time, String error) {
		jdbc.sql("UPDATE notification_outbox SET next_attempt_at = ?, last_error = ? WHERE id = ?")
			.params(time.atOffset(ZoneOffset.UTC), error, id)
			.update();
	}

	/** Removes old alerts: sent and failed ones only tell how delivery went. */
	@Transactional
	public void prune() {
		jdbc.sql("DELETE FROM notification_outbox WHERE created_at < ?").param(now().minus(RETENTION)).update();
	}

	private OffsetDateTime now() {
		return clock.instant().atOffset(ZoneOffset.UTC);
	}

	static String format(Duration duration) {
		StringBuilder text = new StringBuilder();
		if (duration.toDays() > 0) {
			text.append(duration.toDays()).append("d ");
		}
		if (duration.toHours() > 0) {
			text.append(duration.toHoursPart()).append("h ");
		}
		if (duration.toMinutes() > 0) {
			text.append(duration.toMinutesPart()).append("m ");
		}
		return text.append(duration.toSecondsPart()).append('s').toString();
	}

}
