package dev.nightjar.user;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import dev.nightjar.web.ClientNetwork;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Counts failed logins per email and per client address in PostgreSQL, so that every
 * instance enforces the same limits. Each attempt is counted before its password is
 * checked, and the count it gets back is its own, so that concurrent attempts cannot
 * slip past the limit together; an attempt with the right password is taken back.
 */
@Component
class LoginThrottle {

	static final String EMAIL_PARAMETER = "email";

	private final JdbcClient jdbc;

	private final Clock clock;

	private final LoginProperties properties;

	LoginThrottle(JdbcClient jdbc, Clock clock, LoginProperties properties) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.properties = properties;
	}

	/**
	 * Counts an attempt as failed until {@link #recordSuccess} or {@link #release} says
	 * otherwise.
	 * @return when logins become possible again, or empty if this one may proceed
	 */
	Optional<Instant> acquire(HttpServletRequest request) {
		Instant now = clock.instant();
		Duration window = properties.failureWindow();
		return keys(request).stream()
			.map((key) -> count(key, now)
				.filter((count) -> count.failures() > key.limit())
				.map((count) -> count.windowStart().plus(window)))
			.flatMap(Optional::stream)
			.max(Instant::compareTo);
	}

	/** The password was right: forgets the email's failures and takes back the attempt. */
	void recordSuccess(HttpServletRequest request) {
		jdbc.sql("DELETE FROM login_failures WHERE key_hash = :key")
			.param("key", emailKey(request).hash())
			.update();
		uncount(addressKey(request));
	}

	/** The owner proved it holds the address: forgets the failures of the email. */
	void forgetEmail(String email) {
		jdbc.sql("DELETE FROM login_failures WHERE key_hash = :key").param("key", emailKey(email).hash()).update();
	}

	/** Takes back an attempt that must not count as a failure. */
	void release(HttpServletRequest request) {
		keys(request).forEach(this::uncount);
	}

	private Optional<Count> count(Key key, Instant now) {
		return jdbc.sql("""
				INSERT INTO login_failures (key_hash, failures, window_start) VALUES (:key, 1, :now)
				ON CONFLICT (key_hash) DO UPDATE SET
				    failures = CASE WHEN login_failures.window_start > :expired
				                    THEN login_failures.failures + 1 ELSE 1 END,
				    window_start = CASE WHEN login_failures.window_start > :expired
				                        THEN login_failures.window_start ELSE :now END
				RETURNING failures, window_start
				""")
			.param("key", key.hash())
			.param("now", utc(now))
			.param("expired", utc(now.minus(properties.failureWindow())))
			.query((rs, row) -> new Count(rs.getInt("failures"),
					rs.getObject("window_start", OffsetDateTime.class).toInstant()))
			.optional();
	}

	private void uncount(Key key) {
		jdbc.sql("DELETE FROM login_failures WHERE key_hash = :key AND failures <= 1")
			.param("key", key.hash())
			.update();
		jdbc.sql("UPDATE login_failures SET failures = failures - 1 WHERE key_hash = :key")
			.param("key", key.hash())
			.update();
	}

	@Scheduled(fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
	void deleteExpired() {
		jdbc.sql("DELETE FROM login_failures WHERE window_start <= :expired")
			.param("expired", utc(clock.instant().minus(properties.failureWindow())))
			.update();
	}

	private List<Key> keys(HttpServletRequest request) {
		return List.of(emailKey(request), addressKey(request));
	}

	private Key addressKey(HttpServletRequest request) {
		return new Key(hash("address:" + ClientNetwork.of(request)), properties.maxFailuresPerAddress());
	}

	private Key emailKey(HttpServletRequest request) {
		return emailKey(request.getParameter(EMAIL_PARAMETER));
	}

	private Key emailKey(String email) {
		String normalized = (email != null) ? email.strip().toLowerCase(Locale.ROOT) : "";
		return new Key(hash("email:" + normalized), properties.maxFailuresPerEmail());
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

	private static byte[] hash(String key) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is always available", ex);
		}
	}

	private record Key(byte[] hash, int limit) {
	}

	private record Count(int failures, Instant windowStart) {
	}

}
