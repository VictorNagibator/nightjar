package dev.nightjar.user;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** One-time tokens for the links in emails. Only their hashes are stored. */
@Component
class EmailTokens {

	enum Purpose {

		VERIFY, RESET

	}

	private final SecureRandom random = new SecureRandom();

	private final JdbcClient jdbc;

	private final Clock clock;

	EmailTokens(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/**
	 * Replaces the user's token of this kind, unless the last one is younger than
	 * {@code interval}: that keeps anyone from flooding an address with emails.
	 * @return the new token, or empty if it is too soon for another
	 */
	Optional<String> issue(long userId, Purpose purpose, Duration lifetime, Duration interval) {
		byte[] bytes = new byte[32];
		random.nextBytes(bytes);
		String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		Instant now = clock.instant();
		int stored = jdbc.sql("""
				INSERT INTO email_tokens (user_id, purpose, token_hash, created_at, expires_at)
				VALUES (:user, :purpose, :hash, :now, :expires)
				ON CONFLICT (user_id, purpose) DO UPDATE
				SET token_hash = EXCLUDED.token_hash, created_at = EXCLUDED.created_at, expires_at = EXCLUDED.expires_at
				WHERE email_tokens.created_at <= :resendAfter
				""")
			.param("user", userId)
			.param("purpose", purpose.name())
			.param("hash", hash(token))
			.param("now", utc(now))
			.param("expires", utc(now.plus(lifetime)))
			.param("resendAfter", utc(now.minus(interval)))
			.update();
		return (stored > 0) ? Optional.of(token) : Optional.empty();
	}

	/** Takes back a token whose email could not be sent, so that the user may ask again. */
	void revoke(long userId, Purpose purpose) {
		jdbc.sql("DELETE FROM email_tokens WHERE user_id = ? AND purpose = ?").params(userId, purpose.name()).update();
	}

	/**
	 * Uses up the token if it is valid.
	 * @return whose it was, or empty if it is unknown, used or expired
	 */
	Optional<Long> consume(String token, Purpose purpose) {
		if (token == null || token.isBlank() || token.length() > 100) {
			return Optional.empty();
		}
		return jdbc.sql("""
				DELETE FROM email_tokens WHERE token_hash = ? AND purpose = ? AND expires_at > ?
				RETURNING user_id
				""").params(hash(token), purpose.name(), utc(clock.instant())).query(Long.class).optional();
	}

	@Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
	void deleteExpired() {
		jdbc.sql("DELETE FROM email_tokens WHERE expires_at <= ?").param(utc(clock.instant())).update();
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

	private static byte[] hash(String token) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is always available", ex);
		}
	}

}
