package dev.nightjar.user;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Login and logout are handled by Spring Security, see {@link SecurityConfiguration}. */
@RestController
@RequestMapping("/api/v1/auth")
class AccountController {

	private final UserAccounts accounts;

	private final RegistrationThrottle throttle;

	private final Clock clock;

	AccountController(UserAccounts accounts, RegistrationThrottle throttle, Clock clock) {
		this.accounts = accounts;
		this.throttle = throttle;
		this.clock = clock;
	}

	/** Every valid attempt counts towards the limit, including one with a taken email. */
	@PostMapping("/register")
	@ResponseStatus(HttpStatus.CREATED)
	Account register(@Valid @RequestBody RegisterRequest request, HttpServletRequest httpRequest) {
		throttle.recordAttempt(httpRequest).ifPresent(this::refuse);
		long id = accounts.register(request.email(), request.password())
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "This email is already registered"));
		return new Account(id, request.email());
	}

	private void refuse(Instant blockedUntil) {
		// Rounded up, so that a client that waits as told is let in.
		long seconds = Math.max(1, Duration.between(clock.instant(), blockedUntil).toSeconds() + 1);
		var ex = new ErrorResponseException(HttpStatus.TOO_MANY_REQUESTS, ProblemDetail.forStatusAndDetail(
				HttpStatus.TOO_MANY_REQUESTS,
				"Too many registrations from this address; try again in %d seconds".formatted(seconds)), null);
		ex.getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
		throw ex;
	}

	@GetMapping("/me")
	Account me(@AuthenticationPrincipal UserPrincipal user) {
		return new Account(user.id(), user.getUsername());
	}

	record Account(long id, String email) {
	}

}
