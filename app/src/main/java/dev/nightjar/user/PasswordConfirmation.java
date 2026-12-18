package dev.nightjar.user;

import java.time.Instant;
import java.util.Optional;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;

/**
 * Asks a signed-in user for the password before a step that a stolen session must not be
 * enough for. Wrong ones count as failed logins, so a session does not help guessing.
 */
@Component
class PasswordConfirmation {

	private final JdbcClient jdbc;

	private final PasswordEncoder passwordEncoder;

	private final LoginThrottle throttle;

	PasswordConfirmation(JdbcClient jdbc, PasswordEncoder passwordEncoder, LoginThrottle throttle) {
		this.jdbc = jdbc;
		this.passwordEncoder = passwordEncoder;
		this.throttle = throttle;
	}

	/**
	 * Must not run in a transaction that its failure would roll back, count included.
	 * @throws ErrorResponseException 403 if the password is wrong, or 429 after too many
	 * wrong ones
	 */
	void require(UserPrincipal user, String password, HttpServletRequest request) {
		Optional<Instant> blockedUntil = throttle.acquire(user.getUsername(), request);
		if (blockedUntil.isPresent()) {
			throw throttle.refusal(blockedUntil.get());
		}
		boolean right = password != null && jdbc.sql("SELECT password_hash FROM users WHERE id = ?")
			.param(user.id())
			.query(String.class)
			.optional()
			.filter((hash) -> passwordEncoder.matches(password, hash))
			.isPresent();
		if (!right) {
			throw new ErrorResponseException(HttpStatus.FORBIDDEN,
					ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, "The password is wrong"), null);
		}
		throttle.recordSuccess(user.getUsername(), request);
	}

}
