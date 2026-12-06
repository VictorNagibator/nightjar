package dev.nightjar.user;

import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Login and logout are handled by Spring Security, see {@link SecurityConfiguration}. */
@RestController
@Tag(name = "Account", description = "Registering, signing in and out")
@RequestMapping("/api/v1/auth")
class AccountController {

	private final UserAccounts accounts;

	private final RegistrationThrottle throttle;

	AccountController(UserAccounts accounts, RegistrationThrottle throttle) {
		this.accounts = accounts;
		this.throttle = throttle;
	}

	/** Every valid attempt counts towards the limit, including one with a taken email. */
	@PostMapping("/register")
	@ResponseStatus(HttpStatus.CREATED)
	@SecurityRequirements // open to anyone
	Account register(@Valid @RequestBody RegisterRequest request, HttpServletRequest httpRequest) {
		throttle.check(httpRequest);
		long id = accounts.register(request.email(), request.password())
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "This email is already registered"));
		return new Account(id, request.email());
	}

	@GetMapping("/me")
	Account me(@AuthenticationPrincipal UserPrincipal user) {
		return new Account(user.id(), user.getUsername());
	}

	record Account(long id, String email) {
	}

}
