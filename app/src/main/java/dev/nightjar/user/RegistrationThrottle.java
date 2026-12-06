package dev.nightjar.user;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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
 * Counts registration attempts per client address in PostgreSQL, so that every instance
 * enforces the same limit. Accounts are free to create; without a limit one client could
 * make any number of them, and each attempt costs a BCrypt hash.
 */
@Component
class RegistrationThrottle {

	private final JdbcClient jdbc;

	private final Clock clock;

	private final RegistrationProperties properties;

	RegistrationThrottle(JdbcClient jdbc, Clock clock, RegistrationProperties properties) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.properties = properties;
	}

	/**
	 * Counts the attempt and refuses it if the address is over the limit.
	 * @throws ErrorResponseException with status 429 and {@code Retry-After}
	 */
	void check(HttpServletRequest request) {
		check(request, "address:", "Too many registrations from this address; try again in %d seconds");
	}

	/**
	 * Counts a request for an email, such as a new confirmation link, with the same
	 * limit: each costs an email to an address that the client chooses.
	 * @throws ErrorResponseException with status 429 and {@code Retry-After}
	 */
	void checkEmailRequest(HttpServletRequest request) {
		check(request, "email:", "Too many requests from this address; try again in %d seconds");
	}

	private void check(HttpServletRequest request, String scope, String message) {
		recordAttempt(request, scope).ifPresent((blockedUntil) -> {
			// Rounded up, so that a client that waits as told is let in.
			long seconds = Math.max(1, Duration.between(clock.instant(), blockedUntil).toSeconds() + 1);
			var ex = new ErrorResponseException(HttpStatus.TOO_MANY_REQUESTS,
					ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS,
							message.formatted(seconds)),
					null);
			ex.getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
			throw ex;
		});
	}

	/**
	 * Counts the attempt and checks it against the limit in one statement, so that
	 * concurrent attempts cannot overshoot it.
	 * @return when registrations become possible again, or empty if this one may proceed
	 */
	private Optional<Instant> recordAttempt(HttpServletRequest request, String scope) {
		Instant now = clock.instant();
		Window window = jdbc.sql("""
				INSERT INTO registration_attempts (key_hash, attempts, window_start) VALUES (:key, 1, :now)
				ON CONFLICT (key_hash) DO UPDATE SET
				    attempts = CASE WHEN registration_attempts.window_start > :expired
				                    THEN registration_attempts.attempts + 1 ELSE 1 END,
				    window_start = CASE WHEN registration_attempts.window_start > :expired
				                        THEN registration_attempts.window_start ELSE :now END
				RETURNING attempts, window_start
				""")
			.param("key", hash(scope + ClientNetwork.of(request)))
			.param("now", utc(now))
			.param("expired", utc(now.minus(properties.window())))
			.query((rs, row) -> new Window(rs.getInt("attempts"),
					rs.getObject("window_start", OffsetDateTime.class).toInstant()))
			.single();
		if (window.attempts() <= properties.maxPerAddress()) {
			return Optional.empty();
		}
		return Optional.of(window.start().plus(properties.window()));
	}

	@Scheduled(fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
	void deleteExpired() {
		jdbc.sql("DELETE FROM registration_attempts WHERE window_start <= :expired")
			.param("expired", utc(clock.instant().minus(properties.window())))
			.update();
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

	private record Window(int attempts, Instant start) {
	}

}
