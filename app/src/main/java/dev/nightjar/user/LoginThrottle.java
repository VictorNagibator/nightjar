package dev.nightjar.user;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import dev.nightjar.web.ClientNetwork;
import jakarta.servlet.http.HttpServletRequest;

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

	private final AttemptCounter failures;

	private final LoginProperties properties;

	LoginThrottle(JdbcClient jdbc, Clock clock, LoginProperties properties) {
		this.failures = new AttemptCounter(jdbc, clock, "login_failures", "failures", properties.failureWindow());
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
		return keys(email, request).stream()
			.map(this::count)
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
		return count(codeKey(userId));
	}

	/** The code was right: forgets the wrong ones before it. */
	void forgetCodes(long userId) {
		failures.forget(codeKey(userId).value());
	}

	/** The password was right: forgets the email's failures and takes back the attempt. */
	void recordSuccess(HttpServletRequest request) {
		recordSuccess(request.getParameter(EMAIL_PARAMETER), request);
	}

	void recordSuccess(String email, HttpServletRequest request) {
		forgetEmail(email);
		failures.uncount(addressKey(request).value());
	}

	/** The answer to an attempt that {@link #acquire} refused: 429 with Retry-After. */
	ErrorResponseException refusal(Instant blockedUntil) {
		return failures.refusal("Too many failed logins", blockedUntil);
	}

	/** The owner proved it holds the address: forgets the failures of the email. */
	void forgetEmail(String email) {
		failures.forget(emailKey(email).value());
	}

	/** Takes back an attempt that must not count as a failure. */
	void release(HttpServletRequest request) {
		keys(request.getParameter(EMAIL_PARAMETER), request).forEach((key) -> failures.uncount(key.value()));
	}

	private Optional<Instant> count(Key key) {
		return failures.count(key.value(), key.limit());
	}

	@Scheduled(fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
	void deleteExpired() {
		failures.deleteExpired();
	}

	private List<Key> keys(String email, HttpServletRequest request) {
		return List.of(emailKey(email), addressKey(request));
	}

	private Key addressKey(HttpServletRequest request) {
		return new Key("address:" + ClientNetwork.of(request), properties.maxFailuresPerAddress());
	}

	private Key emailKey(String email) {
		String normalized = (email != null) ? email.strip().toLowerCase(Locale.ROOT) : "";
		return new Key("email:" + normalized, properties.maxFailuresPerEmail());
	}

	private Key codeKey(long userId) {
		return new Key("code:" + userId, properties.maxFailuresPerEmail());
	}

	private record Key(String value, int limit) {
	}

}
