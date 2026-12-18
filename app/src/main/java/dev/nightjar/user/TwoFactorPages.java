package dev.nightjar.user;

import dev.nightjar.web.PageController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * The part of the account page that turns two-factor authentication on and off. Both
 * take the password: with a stolen session alone, turning it on would lock the owner out.
 */
@PageController
class TwoFactorPages {

	private static final String BASE = "/account/two-factor";

	private static final String SECTION = "user/two-factor :: section";

	private final TwoFactor twoFactor;

	private final PasswordConfirmation confirmation;

	TwoFactorPages(TwoFactor twoFactor, PasswordConfirmation confirmation) {
		this.twoFactor = twoFactor;
		this.confirmation = confirmation;
	}

	/** Shows the key to add to the authenticator app. */
	@PostMapping(BASE)
	String begin(@AuthenticationPrincipal UserPrincipal user, @RequestParam(defaultValue = "") String password,
			HttpServletRequest request, HttpServletResponse response, Model model) {
		if (confirmed(user, password, request, response, model)) {
			twoFactor.begin(user.id()).ifPresent((secret) -> addKey(model, user, secret));
		}
		return section(user, model);
	}

	/** Turns it on and shows the recovery codes, once. */
	@PostMapping(BASE + "/confirm")
	String confirm(@AuthenticationPrincipal UserPrincipal user, @RequestParam(defaultValue = "") String code,
			HttpServletResponse response, Model model) {
		twoFactor.confirm(user.id(), code)
			.ifPresentOrElse((codes) -> model.addAttribute("recoveryCodes", codes),
					() -> twoFactor.pending(user.id()).ifPresent((secret) -> {
						response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
						model.addAttribute("twoFactorError",
								"This code is wrong. Check that the clock of your phone is right, and try the next one.");
						addKey(model, user, secret);
					}));
		return section(user, model);
	}

	@PostMapping(BASE + "/disable")
	String disable(@AuthenticationPrincipal UserPrincipal user, @RequestParam(defaultValue = "") String password,
			HttpServletRequest request, HttpServletResponse response, Model model) {
		if (confirmed(user, password, request, response, model)) {
			twoFactor.disable(user.id());
		}
		return section(user, model);
	}

	private boolean confirmed(UserPrincipal user, String password, HttpServletRequest request,
			HttpServletResponse response, Model model) {
		try {
			confirmation.require(user, password, request);
			return true;
		}
		catch (ErrorResponseException ex) {
			response.setStatus(ex.getStatusCode().value());
			ex.getHeaders().forEach((name, values) -> values.forEach((value) -> response.addHeader(name, value)));
			model.addAttribute("twoFactorError", ex.getBody().getDetail());
			return false;
		}
	}

	private static void addKey(Model model, UserPrincipal user, byte[] secret) {
		model.addAttribute("key", Totp.base32(secret).replaceAll("(.{4})(?=.)", "$1 "));
		model.addAttribute("qrCode", QrCode.dataUri(Totp.uri(user.getUsername(), secret)));
	}

	private String section(UserPrincipal user, Model model) {
		addStatus(twoFactor, user.id(), model);
		return SECTION;
	}

	/** What the section shows besides a setup under way. */
	static void addStatus(TwoFactor twoFactor, long userId, Model model) {
		model.addAttribute("twoFactorEnabled", twoFactor.enabled(userId));
		model.addAttribute("recoveryCodesLeft", twoFactor.recoveryCodesLeft(userId));
	}

}
