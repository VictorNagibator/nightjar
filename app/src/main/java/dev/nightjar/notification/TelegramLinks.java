package dev.nightjar.notification;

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

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Connects users to Telegram chats by means of short-lived, single-use tokens. */
@Component
class TelegramLinks {

	private static final Duration TOKEN_LIFETIME = Duration.ofMinutes(15);

	private final SecureRandom random = new SecureRandom();

	private final JdbcClient jdbc;

	private final Clock clock;

	TelegramLinks(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/** Replaces any earlier token of the user. */
	@Transactional
	public LinkToken createToken(long userId) {
		byte[] bytes = new byte[32];
		random.nextBytes(bytes);
		// Telegram allows up to 64 of exactly these characters in a start parameter.
		String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		Instant expiresAt = clock.instant().plus(TOKEN_LIFETIME);
		jdbc.sql("""
				INSERT INTO telegram_link_tokens (user_id, token_hash, expires_at) VALUES (?, ?, ?)
				ON CONFLICT (user_id) DO UPDATE
				SET token_hash = excluded.token_hash, expires_at = excluded.expires_at
				""").params(userId, hash(token), utc(expiresAt)).update();
		return new LinkToken(token, expiresAt);
	}

	/** Uses up the token. Returns false if it is unknown or expired. */
	@Transactional
	public boolean link(String token, long chatId) {
		Instant now = clock.instant();
		Optional<Long> userId = jdbc
			.sql("DELETE FROM telegram_link_tokens WHERE token_hash = ? AND expires_at > ? RETURNING user_id")
			.params(hash(token), utc(now))
			.query(Long.class)
			.optional();
		userId.ifPresent(id -> jdbc.sql("""
				INSERT INTO telegram_links (user_id, chat_id, linked_at) VALUES (?, ?, ?)
				ON CONFLICT (user_id) DO UPDATE SET chat_id = excluded.chat_id, linked_at = excluded.linked_at
				""").params(id, chatId, utc(now)).update());
		return userId.isPresent();
	}

	@Transactional(readOnly = true)
	public Optional<Instant> linkedAt(long userId) {
		return jdbc.sql("SELECT linked_at FROM telegram_links WHERE user_id = ?")
			.param(userId)
			.query((rs, _) -> rs.getObject("linked_at", OffsetDateTime.class).toInstant())
			.optional();
	}

	Optional<Long> chatOf(long userId) {
		return jdbc.sql("SELECT chat_id FROM telegram_links WHERE user_id = ?").param(userId).query(Long.class).optional();
	}

	@Transactional
	public void unlinkUser(long userId) {
		jdbc.sql("DELETE FROM telegram_links WHERE user_id = ?").param(userId).update();
		jdbc.sql("DELETE FROM telegram_link_tokens WHERE user_id = ?").param(userId).update();
	}

	@Transactional
	public void unlinkChat(long chatId) {
		jdbc.sql("DELETE FROM telegram_links WHERE chat_id = ?").param(chatId).update();
	}

	private static byte[] hash(String token) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

	record LinkToken(String value, Instant expiresAt) {
	}

}
