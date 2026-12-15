package dev.nightjar.notification;

import java.time.Clock;
import java.time.ZoneOffset;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Which users want alerts by email, at their account's address. */
@Component
class EmailAlerts {

	private final JdbcClient jdbc;

	private final Clock clock;

	EmailAlerts(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	boolean enabled(long userId) {
		return jdbc.sql("SELECT EXISTS (SELECT 1 FROM email_alerts WHERE user_id = ?)")
			.param(userId)
			.query(Boolean.class)
			.single();
	}

	void set(long userId, boolean enabled) {
		if (enabled) {
			jdbc.sql("INSERT INTO email_alerts (user_id, enabled_at) VALUES (?, ?) ON CONFLICT (user_id) DO NOTHING")
				.params(userId, clock.instant().atOffset(ZoneOffset.UTC))
				.update();
		}
		else {
			jdbc.sql("DELETE FROM email_alerts WHERE user_id = ?").param(userId).update();
		}
	}

}
