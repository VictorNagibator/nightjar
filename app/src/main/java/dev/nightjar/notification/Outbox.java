package dev.nightjar.notification;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

import dev.nightjar.incident.IncidentEvent;
import dev.nightjar.user.UserTimeZones;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Alerts are stored in the transaction that changes the incident and sent later, so an
 * alert exists exactly when its incident does, whatever happens to Telegram.
 */
@Component
class Outbox {

	/** Must exceed the time one message can take, or it would be sent twice. */
	private static final Duration LEASE = Duration.ofMinutes(1);

	/** In the owner's zone, named: "2026-12-06 14:03:05 (Asia/Novosibirsk)". */
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss '('VV')'");

	private final JdbcClient jdbc;

	private final UserTimeZones timeZones;

	private final Clock clock;

	Outbox(JdbcClient jdbc, UserTimeZones timeZones, Clock clock) {
		this.jdbc = jdbc;
		this.timeZones = timeZones;
		this.clock = clock;
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	public void on(IncidentEvent event) {
		switch (event) {
			case IncidentEvent.Opened opened -> add(event, "DOWN", """
					🔴 %s is down
					%s
					Reason: %s
					Since: %s""".formatted(opened.monitor().name(), opened.monitor().url(), opened.cause(),
					TIME.withZone(timeZones.of(opened.monitor().userId())).format(opened.startedAt())));
			case IncidentEvent.Recovered recovered -> add(event, "RECOVERED", """
					🟢 %s is up again
					%s
					Downtime: %s""".formatted(recovered.monitor().name(), recovered.monitor().url(),
					format(Duration.between(recovered.startedAt(), recovered.resolvedAt()))));
		}
	}

	/** Skips users without Telegram: they should not get old alerts once they connect. */
	private void add(IncidentEvent event, String type, String text) {
		OffsetDateTime now = now();
		jdbc.sql("""
				INSERT INTO notification_outbox (user_id, incident_id, type, text, next_attempt_at, created_at)
				SELECT user_id, ?, ?, ?, ?, ? FROM telegram_links WHERE user_id = ?
				""").params(event.incidentId(), type, text, now, now, event.monitor().userId()).update();
	}

	/**
	 * Takes the next due message and hides it from other senders for the duration of the
	 * lease. Never overtakes an earlier message about the same incident.
	 */
	@Transactional
	public Optional<Delivery> claim() {
		return jdbc.sql("""
				WITH due AS MATERIALIZED (
				    SELECT o.id FROM notification_outbox o
				    WHERE o.status = 'PENDING' AND o.next_attempt_at <= :now
				      AND NOT EXISTS (
				          SELECT 1 FROM notification_outbox earlier
				          WHERE earlier.incident_id = o.incident_id AND earlier.id < o.id
				            AND earlier.status = 'PENDING')
				    ORDER BY o.next_attempt_at, o.id
				    LIMIT 1
				    FOR UPDATE OF o SKIP LOCKED
				)
				UPDATE notification_outbox o
				SET attempts = o.attempts + 1, next_attempt_at = :leaseEnd
				FROM due
				WHERE o.id = due.id
				RETURNING o.id, o.text, o.attempts, o.created_at,
				    (SELECT l.chat_id FROM telegram_links l WHERE l.user_id = o.user_id) AS chat_id
				""")
			.param("now", now())
			.param("leaseEnd", now().plus(LEASE))
			.query((rs, _) -> new Delivery(rs.getLong("id"), rs.getObject("chat_id", Long.class), rs.getString("text"),
					rs.getInt("attempts"), rs.getObject("created_at", OffsetDateTime.class).toInstant()))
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

	/** @param chatId null if the user has disconnected Telegram in the meantime */
	record Delivery(long id, Long chatId, String text, int attempts, Instant createdAt) {
	}

}
