package dev.nightjar.user;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Personal tokens with which API clients act for a user without a session. Only their
 * hashes are stored, so the table does not hand out working tokens.
 */
@Component
class ApiTokens {

	/** Marks a Nightjar token, so that it can be recognised wherever it leaks. */
	static final String PREFIX = "nj_";

	static final int MAX_PER_USER = 10;

	/** Recording each use would write on every request. */
	private static final Duration LAST_USED_PRECISION = Duration.ofMinutes(1);

	private static final int HINT_LENGTH = 4;

	private final JdbcClient jdbc;

	private final Clock clock;

	private final AccountMail mail;

	ApiTokens(JdbcClient jdbc, Clock clock, AccountMail mail) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.mail = mail;
	}

	/**
	 * @return the new token, the only time it is seen in full, or empty if the user
	 * already has as many tokens as allowed
	 */
	@Transactional
	Optional<CreatedToken> create(long userId, String name) {
		// Locks the user, so that tokens made at once cannot exceed the limit together.
		jdbc.sql("SELECT id FROM users WHERE id = ? FOR UPDATE").param(userId).query(Long.class).single();
		long count = jdbc.sql("SELECT count(*) FROM api_tokens WHERE user_id = ?").param(userId).query(Long.class).single();
		if (count >= MAX_PER_USER) {
			return Optional.empty();
		}
		String token = PREFIX + Secrets.generate();
		Instant now = clock.instant();
		String hint = token.substring(token.length() - HINT_LENGTH);
		long id = jdbc.sql("""
				INSERT INTO api_tokens (user_id, name, token_hash, hint, created_at) VALUES (?, ?, ?, ?, ?)
				RETURNING id
				""").params(userId, name, Secrets.hash(token), hint, utc(now)).query(Long.class).single();
		return Optional.of(new CreatedToken(new ApiToken(id, name, hint, now, null), token));
	}

	/** The user's tokens, newest first. */
	List<ApiToken> list(long userId) {
		return jdbc.sql("""
				SELECT id, name, hint, created_at, last_used_at FROM api_tokens WHERE user_id = ?
				ORDER BY created_at DESC, id DESC
				""").param(userId).query((rs, _) -> new ApiToken(rs.getLong("id"), rs.getString("name"), rs.getString("hint"),
					instant(rs, "created_at"), instant(rs, "last_used_at"))).list();
	}

	/** @return false if the user has no such token */
	boolean revoke(long userId, long id) {
		return jdbc.sql("DELETE FROM api_tokens WHERE id = ? AND user_id = ?").params(id, userId).update() > 0;
	}

	/**
	 * Finds the user whose token this is and records that it was used.
	 * @return empty if the token is unknown or revoked, or its user may not sign in
	 */
	Optional<UserPrincipal> authenticate(String token) {
		if (!token.startsWith(PREFIX) || token.length() > 100) {
			return Optional.empty();
		}
		Optional<Owner> owner = jdbc.sql("""
				SELECT t.id, t.last_used_at, u.id AS user_id, u.email, u.email_verified_at IS NOT NULL AS verified
				FROM api_tokens t JOIN users u ON u.id = t.user_id
				WHERE t.token_hash = ?
				""").param(Secrets.hash(token)).query((rs, _) -> new Owner(rs.getLong("id"), instant(rs, "last_used_at"),
					rs.getLong("user_id"), rs.getString("email"), rs.getBoolean("verified"))).optional();
		if (owner.isEmpty() || !(owner.get().verified() || !mail.enabled())) {
			return Optional.empty();
		}
		Instant now = clock.instant();
		Instant lastUsed = owner.get().lastUsedAt();
		if (lastUsed == null || !lastUsed.isAfter(now.minus(LAST_USED_PRECISION))) {
			jdbc.sql("UPDATE api_tokens SET last_used_at = ? WHERE id = ?").params(utc(now), owner.get().id()).update();
		}
		return Optional.of(new UserPrincipal(owner.get().userId(), owner.get().email(), null));
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
		return (value != null) ? value.toInstant() : null;
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

	/**
	 * @param hint the last characters of the token
	 * @param lastUsedAt to the minute, or null if it was never used
	 */
	record ApiToken(long id, String name, String hint, Instant createdAt, Instant lastUsedAt) {
	}

	record CreatedToken(ApiToken details, String token) {
	}

	private record Owner(long id, Instant lastUsedAt, long userId, String email, boolean verified) {
	}

}
