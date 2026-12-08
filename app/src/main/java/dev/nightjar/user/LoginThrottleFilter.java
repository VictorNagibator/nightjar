package dev.nightjar.user;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Counts each login attempt and refuses it while the email or the client address has
 * too many recent failures, before the password is even looked at: a correct password
 * must not get a different answer, or the limit would not stop guessing.
 */
final class LoginThrottleFilter extends OncePerRequestFilter {

	private final RequestMatcher login;

	private final LoginThrottle throttle;

	private final ProblemResponses problems;

	private final Clock clock;

	LoginThrottleFilter(String loginUrl, LoginThrottle throttle, ProblemResponses problems, Clock clock) {
		this.login = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, loginUrl);
		this.throttle = throttle;
		this.problems = problems;
		this.clock = clock;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !login.matches(request);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		Optional<Instant> blockedUntil = throttle.acquire(request);
		if (blockedUntil.isEmpty()) {
			chain.doFilter(request, response);
			return;
		}
		// Rounded up, so that a client that waits as told is let in.
		long seconds = Math.max(1, Duration.between(clock.instant(), blockedUntil.get()).toSeconds() + 1);
		var ex = new ErrorResponseException(HttpStatus.TOO_MANY_REQUESTS, ProblemDetail.forStatusAndDetail(
				HttpStatus.TOO_MANY_REQUESTS, "Too many failed logins; try again in %d seconds".formatted(seconds)),
				null);
		ex.getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
		problems.send(request, response, ex);
	}

}
