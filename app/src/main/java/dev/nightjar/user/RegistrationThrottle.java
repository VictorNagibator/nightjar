package dev.nightjar.user;

import java.time.Clock;
import java.util.concurrent.TimeUnit;

import dev.nightjar.web.ClientNetwork;
import jakarta.servlet.http.HttpServletRequest;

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

	private final AttemptCounter attempts;

	private final RegistrationProperties properties;

	RegistrationThrottle(JdbcClient jdbc, Clock clock, RegistrationProperties properties) {
		this.attempts = new AttemptCounter(jdbc, clock, "registration_attempts", "attempts", properties.window());
		this.properties = properties;
	}

	/**
	 * Counts the attempt and refuses it if the address is over the limit.
	 * @throws ErrorResponseException with status 429 and {@code Retry-After}
	 */
	void check(HttpServletRequest request) {
		check(request, "address:", "Too many registrations from this address");
	}

	/**
	 * Counts a request for an email, such as a new confirmation link, with the same
	 * limit: each costs an email to an address that the client chooses.
	 * @throws ErrorResponseException with status 429 and {@code Retry-After}
	 */
	void checkEmailRequest(HttpServletRequest request) {
		check(request, "email:", "Too many requests from this address");
	}

	private void check(HttpServletRequest request, String scope, String reason) {
		attempts.count(scope + ClientNetwork.of(request), properties.maxPerAddress()).ifPresent((blockedUntil) -> {
			throw attempts.refusal(reason, blockedUntil);
		});
	}

	@Scheduled(fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
	void deleteExpired() {
		attempts.deleteExpired();
	}

}
