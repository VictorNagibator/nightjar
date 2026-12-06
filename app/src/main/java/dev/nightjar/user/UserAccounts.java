package dev.nightjar.user;

import java.time.ZoneId;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** Stores accounts. Emails are unique regardless of case and kept as entered. */
@Service
class UserAccounts implements UserDetailsService, UserTimeZones {

	static final ZoneId UTC = ZoneId.of("UTC");

	private final JdbcClient jdbc;

	private final PasswordEncoder passwordEncoder;

	UserAccounts(JdbcClient jdbc, PasswordEncoder passwordEncoder) {
		this.jdbc = jdbc;
		this.passwordEncoder = passwordEncoder;
	}

	/** @return the new user's id, or empty if the email is already registered */
	Optional<Long> register(String email, String password, ZoneId timeZone) {
		// Hashed before the duplicate check, so both outcomes take the same time.
		String hash = passwordEncoder.encode(password);
		return jdbc.sql("""
				INSERT INTO users (email, password_hash, time_zone) VALUES (:email, :hash, :zone)
				ON CONFLICT (lower(email)) DO NOTHING
				RETURNING id
				""")
			.param("email", email)
			.param("hash", hash)
			.param("zone", timeZone.getId())
			.query(Long.class)
			.optional();
	}

	@Override
	public ZoneId of(long userId) {
		return jdbc.sql("SELECT time_zone FROM users WHERE id = ?")
			.param(userId)
			.query(String.class)
			.optional()
			.map(ZoneId::of)
			.orElse(UTC);
	}

	void changeTimeZone(long userId, ZoneId timeZone) {
		jdbc.sql("UPDATE users SET time_zone = ? WHERE id = ?").params(timeZone.getId(), userId).update();
	}

	@Override
	public UserPrincipal loadUserByUsername(String email) {
		return jdbc.sql("SELECT id, email, password_hash FROM users WHERE lower(email) = lower(:email)")
			.param("email", email.strip())
			.query((rs, row) -> new UserPrincipal(rs.getLong("id"), rs.getString("email"),
					rs.getString("password_hash")))
			.optional()
			.orElseThrow(() -> new UsernameNotFoundException("No user with this email"));
	}

}
