package dev.nightjar.notification;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Each user's webhook: where alerts are posted, and the secret that signs them. */
@Component
class Webhooks {

	/** Marks a Nightjar webhook secret, so that it can be recognised wherever it leaks. */
	static final String SECRET_PREFIX = "njwh_";

	private final SecureRandom random = new SecureRandom();

	private final JdbcClient jdbc;

	private final Clock clock;

	Webhooks(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	Optional<Webhook> find(long userId) {
		return jdbc.sql("SELECT url, secret, created_at FROM webhooks WHERE user_id = ?")
			.param(userId)
			.query(Webhooks::webhook)
			.optional();
	}

	/** Sets the address. A new webhook gets a secret; a changed one keeps its secret. */
	Webhook save(long userId, String url) {
		return jdbc.sql("""
				INSERT INTO webhooks (user_id, url, secret, created_at) VALUES (?, ?, ?, ?)
				ON CONFLICT (user_id) DO UPDATE SET url = EXCLUDED.url
				RETURNING url, secret, created_at
				""").params(userId, url, newSecret(), utc(clock.instant())).query(Webhooks::webhook).single();
	}

	/** Replaces the secret, for when the old one may have leaked. */
	Optional<Webhook> rotateSecret(long userId) {
		return jdbc.sql("UPDATE webhooks SET secret = ? WHERE user_id = ? RETURNING url, secret, created_at")
			.params(newSecret(), userId)
			.query(Webhooks::webhook)
			.optional();
	}

	void remove(long userId) {
		jdbc.sql("DELETE FROM webhooks WHERE user_id = ?").param(userId).update();
	}

	/** The latest alert meant for the user's webhook, to show how delivery goes. */
	Optional<LastDelivery> lastDelivery(long userId) {
		return jdbc.sql("""
				SELECT status, last_error, created_at FROM notification_outbox
				WHERE user_id = ? AND channel = 'WEBHOOK'
				ORDER BY id DESC LIMIT 1
				""")
			.param(userId)
			.query((rs, _) -> new LastDelivery(rs.getString("status"), rs.getString("last_error"),
					rs.getObject("created_at", OffsetDateTime.class).toInstant()))
			.optional();
	}

	/**
	 * The signature of a request: HMAC-SHA256 of the timestamp, a dot and the body, so
	 * that a receiver can refuse a request replayed later.
	 * @return {@code sha256=} and the hex digest
	 */
	static String signature(String secret, long timestamp, String body) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			byte[] digest = mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8));
			return "sha256=" + HexFormat.of().formatHex(digest);
		}
		catch (NoSuchAlgorithmException | InvalidKeyException ex) {
			throw new IllegalStateException("HmacSHA256 is always available", ex);
		}
	}

	private String newSecret() {
		byte[] bytes = new byte[32];
		random.nextBytes(bytes);
		return SECRET_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private static Webhook webhook(ResultSet rs, int row) throws SQLException {
		return new Webhook(rs.getString("url"), rs.getString("secret"),
				rs.getObject("created_at", OffsetDateTime.class).toInstant());
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

	record Webhook(String url, String secret, Instant createdAt) {
	}

	/** @param status PENDING, SENT or FAILED */
	record LastDelivery(String status, String lastError, Instant createdAt) {
	}

}
