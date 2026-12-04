package dev.nightjar.user;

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
@RequestMapping("/api/v1/auth")
class AccountController {

	private final UserAccounts accounts;

	AccountController(UserAccounts accounts) {
		this.accounts = accounts;
	}

	@PostMapping("/register")
	@ResponseStatus(HttpStatus.CREATED)
	Account register(@Valid @RequestBody RegisterRequest request) {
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
