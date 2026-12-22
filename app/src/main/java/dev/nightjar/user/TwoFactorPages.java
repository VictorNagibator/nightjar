package dev.nightjar.user;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import dev.nightjar.web.PageController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * The part of the account page that turns two-factor authentication on and off and makes
 * new recovery codes. All take the password: with a stolen session alone, turning it on
 * would lock the owner out, and recovery codes would let the thief in for good.
 * Finishing a setup takes none, so it neither shows the key again nor lets codes be guessed.
 */
@PageController
class TwoFactorPages {

	private static final String BASE = "/account/two-factor";

	private static final String SECTION = "user/two-factor :: section";

	private final TwoFactor twoFactor;

	private final PasswordConfirmation confirmation;

	private final LoginThrottle throttle;

	TwoFactorPages(TwoFactor twoFactor, PasswordConfirmation confirmation, LoginThrottle throttle) {
		this.twoFactor = twoFactor;
		this.confirmation = confirmation;
		this.throttle = throttle;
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
			HttpSession session, HttpServletResponse response, Model model) {
		// Without a setup there is nothing to guess, and counting would only lock the user out.
		if (!twoFactor.pending(user.id())) {
			if (!twoFactor.enabled(user.id())) {
				response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
				model.addAttribute("twoFactorError", "This setup has expired. Start again");
			}
			return section(user, model);
		}
		Optional<Instant> blockedUntil = throttle.acquireCode(user.id());
		if (blockedUntil.isPresent()) {
			addError(throttle.refusal(blockedUntil.get()), response, model);
			return section(user, model);
		}
		Optional<List<String>> recoveryCodes = twoFactor.confirm(user.id(), code, session.getId());
		if (recoveryCodes.isPresent()) {
			throttle.forgetCodes(user.id());
			model.addAttribute("recoveryCodes", recoveryCodes.get());
			model.addAttribute("justTurnedOn", true);
		}
		else {
			response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
			model.addAttribute("twoFactorError",
					"This code is wrong. Check that the clock of your phone is right, and try the next one.");
			model.addAttribute("codeExpected", true);
		}
		return section(user, model);
	}

	/** Shows new recovery codes, once; the old ones stop working. */
	@PostMapping(BASE + "/recovery-codes")
	String renewRecoveryCodes(@AuthenticationPrincipal UserPrincipal user,
			@RequestParam(defaultValue = "") String password, HttpServletRequest request, HttpServletResponse response,
			Model model) {
		if (confirmed(user, password, request, response, model)) {
			twoFactor.renewRecoveryCodes(user.id()).ifPresent((codes) -> model.addAttribute("recoveryCodes", codes));
		}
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
			addError(ex, response, model);
			return false;
		}
	}

	private static void addError(ErrorResponseException ex, HttpServletResponse response, Model model) {
		response.setStatus(ex.getStatusCode().value());
		ex.getHeaders().forEach((name, values) -> values.forEach((value) -> response.addHeader(name, value)));
		model.addAttribute("twoFactorError", ex.getBody().getDetail());
	}

	private static void addKey(Model model, UserPrincipal user, byte[] secret) {
		model.addAttribute("codeExpected", true);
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
