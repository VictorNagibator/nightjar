package dev.nightjar.user;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Counts failed logins per email and per client address in PostgreSQL, so that every
 * instance enforces the same limits. Concurrent attempts may overshoot a limit slightly,
 * by at most as many as run at once.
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

	/** @return when logins become possible again, or empty if they are possible now */
	Optional<Instant> blockedUntil(HttpServletRequest request) {
		Instant now = clock.instant();
		return keys(request).stream()
			.map((key) -> blockedUntil(key.hash(), key.limit(), now))
			.flatMap(Optional::stream)
			.max(Instant::compareTo);
	}

	void recordFailure(HttpServletRequest request) {
		Instant now = clock.instant();
		for (Key key : keys(request)) {
			jdbc.sql("""
					INSERT INTO login_failures (key_hash, failures, window_start) VALUES (:key, 1, :now)
					ON CONFLICT (key_hash) DO UPDATE SET
					    failures = CASE WHEN login_failures.window_start > :expired
					                    THEN login_failures.failures + 1 ELSE 1 END,
					    window_start = CASE WHEN login_failures.window_start > :expired
					                        THEN login_failures.window_start ELSE :now END
					""")
				.param("key", key.hash())
				.param("now", utc(now))
				.param("expired", utc(now.minus(properties.failureWindow())))
				.update();
		}
	}

	/** Forgets the email's failures; the address keeps its count. */
	void recordSuccess(HttpServletRequest request) {
		jdbc.sql("DELETE FROM login_failures WHERE key_hash = :key")
			.param("key", emailKey(request).hash())
			.update();
	}

	@Scheduled(fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
	void deleteExpired() {
		jdbc.sql("DELETE FROM login_failures WHERE window_start <= :expired")
			.param("expired", utc(clock.instant().minus(properties.failureWindow())))
			.update();
	}

	private Optional<Instant> blockedUntil(byte[] keyHash, int limit, Instant now) {
		Duration window = properties.failureWindow();
		return jdbc.sql("""
				SELECT window_start FROM login_failures
				WHERE key_hash = :key AND failures >= :limit AND window_start > :expired
				""")
			.param("key", keyHash)
			.param("limit", limit)
			.param("expired", utc(now.minus(window)))
			.query((rs, row) -> rs.getObject("window_start", OffsetDateTime.class).toInstant())
			.optional()
			.map((windowStart) -> windowStart.plus(window));
	}

	private List<Key> keys(HttpServletRequest request) {
		return List.of(emailKey(request),
				new Key(hash("address:" + clientNetwork(request)), properties.maxFailuresPerAddress()));
	}

	private Key emailKey(HttpServletRequest request) {
		String email = request.getParameter(EMAIL_PARAMETER);
		String normalized = (email != null) ? email.strip().toLowerCase(Locale.ROOT) : "";
		return new Key(hash("email:" + normalized), properties.maxFailuresPerEmail());
	}

	/**
	 * The client's IPv4 address, or its IPv6 /64 network: one client usually has a whole
	 * one and could otherwise change address with every attempt.
	 */
	static String clientNetwork(HttpServletRequest request) {
		String remote = request.getRemoteAddr();
		InetAddress address;
		try {
			address = InetAddress.ofLiteral(remote);
		}
		catch (IllegalArgumentException ex) {
			return remote;
		}
		if (address instanceof Inet6Address) {
			return HexFormat.of().formatHex(Arrays.copyOf(address.getAddress(), 8)) + "/64";
		}
		return address.getHostAddress();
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

}
