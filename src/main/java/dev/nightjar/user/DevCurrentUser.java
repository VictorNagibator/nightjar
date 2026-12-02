package dev.nightjar.user;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Treats every request as coming from one local user until authentication exists.
 * Outside the dev profile there is no {@link CurrentUser}, so the application
 * refuses to start rather than expose an open API.
 */
@Component
@Profile("dev")
class DevCurrentUser implements CurrentUser {

	private static final String EMAIL = "dev@nightjar.local";

	private final long id;

	DevCurrentUser(JdbcClient jdbc) {
		// '!' is not a valid hash, so nobody can ever log in as this user.
		jdbc.sql("""
				INSERT INTO users (email, password_hash) VALUES (:email, '!')
				ON CONFLICT (lower(email)) DO NOTHING
				""").param("email", EMAIL).update();
		this.id = jdbc.sql("SELECT id FROM users WHERE lower(email) = :email")
			.param("email", EMAIL)
			.query(Long.class)
			.single();
	}

	@Override
	public long id() {
		return id;
	}

}
