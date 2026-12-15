package dev.nightjar.notification;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

import dev.nightjar.incident.IncidentEvent;
import dev.nightjar.monitor.MonitorInfo;
import dev.nightjar.user.UserEmails;
import dev.nightjar.user.UserTimeZones;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Alerts are stored in the transaction that changes the incident and sent later, so an
 * alert exists exactly when its incident does, whatever happens to Telegram or the
 * mail server.
 */
@Component
class Outbox {

	/** Must exceed the time one message can take, or it would be sent twice. */
	private static final Duration LEASE = Duration.ofMinutes(1);

	/** In the owner's zone, named: "2026-12-06 14:03:05 (Asia/Novosibirsk)". */
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss '('VV')'");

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
			}
			case IncidentEvent.Recovered recovered -> {
				type = "RECOVERED";
				message = """
						%s is up again
						%s
						Downtime: %s""".formatted(monitor.name(), monitor.url(),
						format(Duration.between(recovered.startedAt(), recovered.resolvedAt())));
			}
		}
		add(event, Channel.TELEGRAM, type, (type.equals("DOWN") ? "🔴 " : "🟢 ") + message);
		if (emails.enabled()) {
			add(event, Channel.EMAIL, type, message);
		}
	}

	/**
	 * Only for users who have turned the channel on: they should not get old alerts once
	 * they do.
	 */
	private void add(IncidentEvent event, Channel channel, String type, String text) {
		String settings = switch (channel) {
			case TELEGRAM -> "telegram_links";
			case EMAIL -> "email_alerts";
		};
		OffsetDateTime now = now();
		jdbc.sql("""
				INSERT INTO notification_outbox (user_id, incident_id, channel, type, text, next_attempt_at, created_at)
				SELECT user_id, ?, ?, ?, ?, ?, ? FROM %s WHERE user_id = ?
				""".formatted(settings))
			.params(event.incidentId(), channel.name(), type, text, now, now, event.monitor().userId())
			.update();
	}

	/**
	 * Takes the channel's next due message and hides it from other senders for the
	 * duration of the lease. Never overtakes an earlier message about the same incident on
	 * the same channel.
	 */
	@Transactional
	public Optional<Delivery> claim(Channel channel) {
		return jdbc.sql("""
				WITH due AS MATERIALIZED (
				    SELECT o.id FROM notification_outbox o
				    WHERE o.status = 'PENDING' AND o.channel = :channel AND o.next_attempt_at <= :now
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

	@Transactional
	public void retryAt(long id, Instant time, String error) {
		jdbc.sql("UPDATE notification_outbox SET next_attempt_at = ?, last_error = ? WHERE id = ?")
			.params(time.atOffset(ZoneOffset.UTC), error, id)
			.update();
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
