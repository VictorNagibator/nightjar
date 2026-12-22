package dev.nightjar.user;

import java.time.ZoneId;
import java.util.List;
import java.util.stream.Stream;

import dev.nightjar.web.Htmx;
import dev.nightjar.web.PageController;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** The signed-in user's own account. */
@PageController
class AccountSettingsPages {

	/** Regions and cities, as browsers name them; not the aliases kept for compatibility. */
	static final List<String> TIME_ZONES = ZoneId.getAvailableZoneIds()
		.stream()
		.filter((id) -> id.equals("UTC") || (id.matches("(Africa|America|Antarctica|Arctic|Asia|Atlantic|Australia"
				+ "|Europe|Indian|Pacific)/[A-Za-z_/-]+")))
		.sorted()
		.toList();

	private final UserAccounts accounts;

	private final ApiTokens tokens;

	private final PasswordConfirmation confirmation;

	private final TwoFactor twoFactor;

	AccountSettingsPages(UserAccounts accounts, ApiTokens tokens, PasswordConfirmation confirmation,
			TwoFactor twoFactor) {
		this.accounts = accounts;
		this.tokens = tokens;
		this.confirmation = confirmation;
		this.twoFactor = twoFactor;
	}

	@GetMapping("/account")
	String show(@AuthenticationPrincipal UserPrincipal user, Model model) {
		addTokens(model, user.id());
		TwoFactorPages.addStatus(twoFactor, user.id(), model);
		return form(model, accounts.of(user.id()).getId(), false);
	}

	@PostMapping("/account")
	String save(@AuthenticationPrincipal UserPrincipal user, @Valid @ModelAttribute AccountSettings settings,
			BindingResult binding, HttpServletResponse response, Model model) {
		if (binding.hasErrors()) {
			response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
			model.addAttribute("error", "Choose a time zone from the list.");
			return form(model, accounts.of(user.id()).getId(), false) + " :: form";
		}
		accounts.changeTimeZone(user.id(), ZoneId.of(settings.timeZone()));
		return form(model, settings.timeZone(), true) + " :: form";
	}

	/** Shows the new token once, above the list. */
	@PostMapping("/account/tokens")
	String createToken(@AuthenticationPrincipal UserPrincipal user,
			@Valid @ModelAttribute ApiTokenController.CreateTokenRequest request, BindingResult binding,
			HttpServletResponse response, Model model) {
		if (binding.hasErrors()) {
			response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
			model.addAttribute("tokenError", "Name the token: up to 100 characters.");
		}
		else {
			tokens.create(user.id(), request.name().strip()).ifPresentOrElse(
					(created) -> model.addAttribute("createdToken", created), () -> {
						response.setStatus(HttpStatus.CONFLICT.value());
						model.addAttribute("tokenError", "You already have %d tokens, the most allowed. Revoke one first."
							.formatted(ApiTokens.MAX_PER_USER));
					});
		}
		addTokens(model, user.id());
		return "user/account :: tokens";
	}

	@DeleteMapping("/account/tokens/{id}")
	String revokeToken(@AuthenticationPrincipal UserPrincipal user, @PathVariable long id, Model model) {
		tokens.revoke(user.id(), id);
		addTokens(model, user.id());
		return "user/account :: tokens";
	}

	/** Signs the user out everywhere, here too. */
	@PostMapping("/account/password")
	String changePassword(@AuthenticationPrincipal UserPrincipal user, @Valid @ModelAttribute PasswordChange change,
			BindingResult binding, HttpServletRequest request, HttpServletResponse response, Model model)
			throws ServletException {
		if (binding.hasErrors()) {
			response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
			model.addAttribute("passwordError",
					"New password: " + binding.getFieldErrors().getFirst().getDefaultMessage());
			return "user/account :: password";
		}
		try {
			confirmation.require(user, change.currentPassword(), request);
		}
		catch (ErrorResponseException ex) {
			response.setStatus(ex.getStatusCode().value());
			ex.getHeaders().forEach((name, values) -> values.forEach((value) -> response.addHeader(name, value)));
			model.addAttribute("passwordError", ex.getBody().getDetail());
			return "user/account :: password";
		}
		accounts.changePassword(user.id(), change.newPassword());
		request.logout();
		Htmx.redirect(response, SecurityConfiguration.LOGIN_PAGE + "?reset");
		return "user/account :: password";
	}

	@PostMapping("/account/delete")
	String delete(@AuthenticationPrincipal UserPrincipal user, @RequestParam(defaultValue = "") String password,
			HttpServletRequest request, HttpServletResponse response, Model model) throws ServletException {
		try {
			confirmation.require(user, password, request);
		}
		catch (ErrorResponseException ex) {
			response.setStatus(ex.getStatusCode().value());
			ex.getHeaders().forEach((name, values) -> values.forEach((value) -> response.addHeader(name, value)));
			model.addAttribute("deletionError", ex.getBody().getDetail());
			return "user/account :: deletion";
		}
		accounts.delete(user.id());
		request.logout();
		Htmx.redirect(response, SecurityConfiguration.LOGIN_PAGE + "?deleted");
		return "user/account :: deletion";
	}

	private void addTokens(Model model, long userId) {
		model.addAttribute("tokens", tokens.list(userId));
		model.addAttribute("tokenLimit", ApiTokens.MAX_PER_USER);
	}

	private static String form(Model model, String selected, boolean saved) {
		model.addAttribute("selected", selected);
		model.addAttribute("zones", TIME_ZONES.contains(selected) ? TIME_ZONES
				: Stream.concat(Stream.of(selected), TIME_ZONES.stream()).toList());
		model.addAttribute("saved", saved);
		return "user/account";
	}

}
