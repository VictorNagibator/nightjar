package dev.nightjar.user;

import java.time.ZoneId;
import java.util.Optional;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Stores accounts. Emails are unique regardless of case and kept as entered. */
@Service
class UserAccounts implements UserDetailsService, UserTimeZones {

	static final ZoneId UTC = ZoneId.of("UTC");

	private final JdbcClient jdbc;

	private final PasswordEncoder passwordEncoder;

	private final AccountMail mail;

	private final ApplicationEventPublisher events;

	UserAccounts(JdbcClient jdbc, PasswordEncoder passwordEncoder, AccountMail mail,
			ApplicationEventPublisher events) {
		this.jdbc = jdbc;
		this.passwordEncoder = passwordEncoder;
		this.mail = mail;
		this.events = events;
	}

	/**
	 * @param verified whether the email counts as confirmed from the start: when this
	 * server sends no email, nobody could confirm it
	 * @return the new user's id, or empty if the email is already registered
	 */
	Optional<Long> register(String email, String password, ZoneId timeZone, boolean verified) {
		// Hashed before the duplicate check, so both outcomes take the same time.
		String hash = passwordEncoder.encode(password);
		return jdbc.sql("""
				INSERT INTO users (email, password_hash, time_zone, email_verified_at)
				VALUES (:email, :hash, :zone, CASE WHEN :verified THEN now() END)
				ON CONFLICT (lower(email)) DO NOTHING
				RETURNING id
				""")
			.param("email", email)
			.param("hash", hash)
			.param("zone", timeZone.getId())
			.param("verified", verified)
			.query(Long.class)
			.optional();
	}

	Optional<Account> findByEmail(String email) {
		return jdbc.sql("SELECT id, email, email_verified_at IS NOT NULL AS verified FROM users WHERE lower(email) = lower(?)")
			.param(email.strip())
			.query(Account.class)
			.optional();
	}

	boolean exists(long userId) {
		return jdbc.sql("SELECT EXISTS (SELECT 1 FROM users WHERE id = ?)").param(userId).query(Boolean.class).single();
	}

	boolean isVerified(long userId) {
		return jdbc.sql("SELECT email_verified_at IS NOT NULL FROM users WHERE id = ?")
			.param(userId)
			.query(Boolean.class)
			.optional()
			.orElse(false);
	}

	/** @return the user's email, or empty if the user no longer exists */
	Optional<String> markVerified(long userId) {
		return jdbc.sql("""
				UPDATE users SET email_verified_at = COALESCE(email_verified_at, now()) WHERE id = ?
				RETURNING email
				""").param(userId).query(String.class).optional();
	}

	/**
	 * Sets a new password, signs the user out everywhere and revokes their API tokens:
	 * whoever knew the old password may be signed in, or have made a token. A reset link
	 * sent before stops working.
	 * @return the account's email address
	 */
	@Transactional
	String changePassword(long userId, String password) {
		String email = jdbc.sql("UPDATE users SET password_hash = ? WHERE id = ? RETURNING email")
			.params(passwordEncoder.encode(password), userId)
			.query(String.class)
			.single();
		// Sessions name their user by the email as stored.
		jdbc.sql("DELETE FROM spring_session WHERE principal_name = ?").param(email).update();
		jdbc.sql("DELETE FROM api_tokens WHERE user_id = ?").param(userId).update();
		jdbc.sql("DELETE FROM email_tokens WHERE user_id = ? AND purpose = ?")
			.params(userId, EmailTokens.Purpose.RESET.name())
			.update();
		return email;
	}

	/** Signs the user out everywhere but in the given session. */
	void endOtherSessions(long userId, String sessionId) {
		jdbc.sql("""
				DELETE FROM spring_session
				WHERE principal_name = (SELECT email FROM users WHERE id = ?) AND session_id <> ?
				""").params(userId, sessionId).update();
	}

	/**
	 * Deletes the account and, by cascade, all that belongs to it: monitors with their
	 * history, status pages, alert settings and alerts not sent yet, tokens. Signs the
	 * user out everywhere.
	 */
	@Transactional
	void delete(long userId) {
		events.publishEvent(new AccountDeletion(userId));
		jdbc.sql("DELETE FROM users WHERE id = ? RETURNING email")
			.param(userId)
			.query(String.class)
			.optional()
			.ifPresent((email) -> jdbc.sql("DELETE FROM spring_session WHERE principal_name = ?").param(email).update());
	}

	record Account(long id, String email, boolean verified) {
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

	/**
	 * A user whose email awaits confirmation is disabled while this server sends email;
	 * should it stop, nobody could confirm, so everyone is let in.
	 */
	@Override
	public UserPrincipal loadUserByUsername(String email) {
		return jdbc.sql("""
				SELECT id, email, password_hash, email_verified_at IS NOT NULL AS verified
				FROM users WHERE lower(email) = lower(:email)
				""")
			.param("email", email.strip())
			.query((rs, row) -> new UserPrincipal(rs.getLong("id"), rs.getString("email"),
					rs.getString("password_hash"), rs.getBoolean("verified") || !mail.enabled()))
			.optional()
			.orElseThrow(() -> new UsernameNotFoundException("No user with this email"));
	}

}
