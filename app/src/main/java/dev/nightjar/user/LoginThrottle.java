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

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;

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
		return acquire(request.getParameter(EMAIL_PARAMETER), request);
	}

	/** The same for a password asked for outside the login form. */
	Optional<Instant> acquire(String email, HttpServletRequest request) {
		Instant now = clock.instant();
		return keys(email, request).stream()
			.map((key) -> countAndCheck(key, now))
			.flatMap(Optional::stream)
			.max(Instant::compareTo);
	}

	/**
	 * Counts an attempt at the code of the second factor as failed until
	 * {@link #forgetCodes} says otherwise. Counted apart from the email, whose failures a
	 * password reset forgets: holding the mailbox must not help guessing the code.
	 * @return when codes are taken again, or empty if this one may be checked
	 */
	Optional<Instant> acquireCode(long userId) {
		return countAndCheck(codeKey(userId), clock.instant());
	}

	/** The code was right: forgets the wrong ones before it. */
	void forgetCodes(long userId) {
		forget(codeKey(userId));
	}

	/** The password was right: forgets the email's failures and takes back the attempt. */
	void recordSuccess(HttpServletRequest request) {
		recordSuccess(request.getParameter(EMAIL_PARAMETER), request);
	}

	void recordSuccess(String email, HttpServletRequest request) {
		forgetEmail(email);
		uncount(addressKey(request));
	}

	/** The answer to an attempt that {@link #acquire} refused: 429 with Retry-After. */
	ErrorResponseException refusal(Instant blockedUntil) {
		// Rounded up, so that a client that waits as told is let in.
		long seconds = Math.max(1, Duration.between(clock.instant(), blockedUntil).toSeconds() + 1);
		var ex = new ErrorResponseException(HttpStatus.TOO_MANY_REQUESTS, ProblemDetail.forStatusAndDetail(
				HttpStatus.TOO_MANY_REQUESTS, "Too many failed logins; try again in %d seconds".formatted(seconds)),
				null);
		ex.getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
		return ex;
	}

	/** The owner proved it holds the address: forgets the failures of the email. */
	void forgetEmail(String email) {
		forget(emailKey(email));
	}

	/** Takes back an attempt that must not count as a failure. */
	void release(HttpServletRequest request) {
		keys(request.getParameter(EMAIL_PARAMETER), request).forEach(this::uncount);
	}

	private void forget(Key key) {
		jdbc.sql("DELETE FROM login_failures WHERE key_hash = :key").param("key", key.hash()).update();
	}

	private Optional<Instant> countAndCheck(Key key, Instant now) {
		return count(key, now).filter((count) -> count.failures() > key.limit())
			.map((count) -> count.windowStart().plus(properties.failureWindow()));
	}

	private Optional<Count> count(Key key, Instant now) {
		return jdbc.sql("""
				INSERT INTO login_failures (key_hash, failures, window_start) VALUES (:key, 1, :now)
				ON CONFLICT (key_hash) DO UPDATE SET
				    failures = CASE WHEN login_failures.window_start > :expired AND login_failures.failures > 0
				                    THEN login_failures.failures + 1 ELSE 1 END,
				    window_start = CASE WHEN login_failures.window_start > :expired AND login_failures.failures > 0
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
		// One statement: two logins that end together would both see the other's attempt.
		jdbc.sql("UPDATE login_failures SET failures = failures - 1 WHERE key_hash = :key AND failures > 0")
			.param("key", key.hash())
			.update();
	}

	@Scheduled(fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
	void deleteExpired() {
		jdbc.sql("DELETE FROM login_failures WHERE window_start <= :expired")
			.param("expired", utc(clock.instant().minus(properties.failureWindow())))
			.update();
	}

	private List<Key> keys(String email, HttpServletRequest request) {
		return List.of(emailKey(email), addressKey(request));
	}

	private Key addressKey(HttpServletRequest request) {
		return new Key(hash("address:" + ClientNetwork.of(request)), properties.maxFailuresPerAddress());
	}

	private Key emailKey(String email) {
		String normalized = (email != null) ? email.strip().toLowerCase(Locale.ROOT) : "";
		return new Key(hash("email:" + normalized), properties.maxFailuresPerEmail());
	}

	private Key codeKey(long userId) {
		return new Key(hash("code:" + userId), properties.maxFailuresPerEmail());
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
