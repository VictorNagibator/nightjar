package dev.nightjar.user;

import java.time.ZoneId;

import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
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

	private final AccountEmails emails;

	private final PasswordConfirmation confirmation;

	AccountController(UserAccounts accounts, RegistrationThrottle throttle, AccountEmails emails,
			PasswordConfirmation confirmation) {
		this.accounts = accounts;
		this.throttle = throttle;
		this.emails = emails;
		this.confirmation = confirmation;
	}

	/** Every valid attempt counts towards the limit, including one with a taken email. */
	@PostMapping("/register")
	@ResponseStatus(HttpStatus.CREATED)
	@SecurityRequirements // open to anyone
	Account register(@Valid @RequestBody RegisterRequest request, HttpServletRequest httpRequest) {
		throttle.check(httpRequest);
		long id = accounts.register(request.email(), request.password(), request.zone(), !emails.enabled())
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "This email is already registered"));
		emails.sendVerification(id, request.email());
		return new Account(id, request.email(), request.zone().getId(), !emails.enabled());
	}

	@GetMapping("/me")
	Account me(@AuthenticationPrincipal UserPrincipal user) {
		return new Account(user.id(), user.getUsername(), accounts.of(user.id()).getId(),
				accounts.isVerified(user.id()));
	}

	/** Replaces the settings of the signed-in user's account. */
	@PutMapping("/me")
	Account update(@AuthenticationPrincipal UserPrincipal user, @Valid @RequestBody AccountSettings settings) {
		accounts.changeTimeZone(user.id(), ZoneId.of(settings.timeZone()));
		return me(user);
	}

	/**
	 * Changes the password, ends every session of the user, this one included, and revokes
	 * their API tokens. API tokens cannot do this.
	 */
	@PostMapping("/me/password")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void changePassword(@AuthenticationPrincipal UserPrincipal user, @Valid @RequestBody PasswordChange change,
			HttpServletRequest request) throws ServletException {
		confirmation.require(user, change.currentPassword(), request);
		accounts.changePassword(user.id(), change.newPassword());
		request.logout();
	}

	/**
	 * Deletes the signed-in user's account with everything in it, for good. A POST, since
	 * proxies may drop the body of a DELETE. API tokens cannot do this.
	 */
	@PostMapping("/me/deletion")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@AuthenticationPrincipal UserPrincipal user, @Valid @RequestBody DeletionRequest deletion,
			HttpServletRequest request) throws ServletException {
		confirmation.require(user, deletion.password(), request);
		accounts.delete(user.id());
		request.logout();
	}

	record DeletionRequest(@NotNull String password) {
	}

	/**
	 * @param timeZone in which days start, for daily statistics, status pages and alerts
	 * @param emailVerified false until the link sent to the address is followed; such an
	 * account cannot sign in while this server sends email
	 */
	record Account(long id, String email, String timeZone, boolean emailVerified) {
	}

}
