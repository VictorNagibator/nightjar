package dev.nightjar.user;

import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** Stores accounts. Emails are unique regardless of case and kept as entered. */
@Service
class UserAccounts implements UserDetailsService {

	private final JdbcClient jdbc;

	private final PasswordEncoder passwordEncoder;

	UserAccounts(JdbcClient jdbc, PasswordEncoder passwordEncoder) {
		this.jdbc = jdbc;
		this.passwordEncoder = passwordEncoder;
	}

	/** @return the new user's id, or empty if the email is already registered */
	Optional<Long> register(String email, String password) {
		// Hashed before the duplicate check, so both outcomes take the same time.
		String hash = passwordEncoder.encode(password);
		return jdbc.sql("""
				INSERT INTO users (email, password_hash) VALUES (:email, :hash)
				ON CONFLICT (lower(email)) DO NOTHING
				RETURNING id
				""").param("email", email).param("hash", hash).query(Long.class).optional();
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
