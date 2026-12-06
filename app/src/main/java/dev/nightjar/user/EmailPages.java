package dev.nightjar.user;

import dev.nightjar.web.Htmx;
import dev.nightjar.web.PageController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Where the links in emails lead, and the forms that ask for them. They exist only
 * while this server sends email.
 */
@PageController
class EmailPages {

	private static final String RESEND = "/verify-email/resend";

	private static final String RESET = "/password-reset";

	private final AccountEmails emails;

	private final RegistrationThrottle throttle;

	EmailPages(AccountEmails emails, RegistrationThrottle throttle) {
		this.emails = emails;
		this.throttle = throttle;
	}

	@GetMapping("/verify-email")
	String verifyForm(@RequestParam(defaultValue = "") String token, Model model) {
		requireEnabled();
		model.addAttribute("token", token);
		return "user/verify-email";
	}

	@PostMapping("/verify-email")
	String verify(@RequestParam(defaultValue = "") String token, HttpServletResponse response, Model model) {
		requireEnabled();
		if (emails.verify(token)) {
			Htmx.redirect(response, SecurityConfiguration.LOGIN_PAGE + "?verified");
			return "user/verify-email :: form";
		}
		response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
		model.addAttribute("token", token);
		model.addAttribute("invalid", true);
		return "user/verify-email :: form";
	}

	@GetMapping(RESEND)
	String resendForm(Model model) {
		requireEnabled();
		return resend(model, null, null);
	}

	@PostMapping(RESEND)
	String resend(@RequestParam(defaultValue = "") String email, HttpServletRequest request,
			HttpServletResponse response, Model model) {
		requireEnabled();
		String alert = throttled(request, response);
		if (alert == null) {
			emails.resendVerification(email);
		}
		return resend(model, (alert == null)
				? "If an account with this address awaits confirmation, a new link is on its way." : null, alert)
				+ " :: form";
	}

	@GetMapping(RESET)
	String resetRequestForm(Model model) {
		requireEnabled();
		return reset(model, null, null);
	}

	@PostMapping(RESET)
	String requestReset(@RequestParam(defaultValue = "") String email, HttpServletRequest request,
			HttpServletResponse response, Model model) {
		requireEnabled();
		String alert = throttled(request, response);
		if (alert == null) {
			emails.requestPasswordReset(email);
		}
		return reset(model, (alert == null) ? "If the address has an account, a link is on its way." : null, alert)
				+ " :: form";
	}

	@GetMapping(RESET + "/confirm")
	String newPasswordForm(@RequestParam(defaultValue = "") String token, Model model) {
		requireEnabled();
		model.addAttribute("token", token);
		return "user/password-reset";
	}

	@PostMapping(RESET + "/confirm")
	String resetPassword(@Valid @ModelAttribute NewPassword form, BindingResult binding,
			HttpServletResponse response, Model model) {
		requireEnabled();
		model.addAttribute("token", form.token());
		if (binding.hasErrors()) {
			response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
			model.addAttribute("passwordError", binding.getFieldError("password").getDefaultMessage());
			return "user/password-reset :: form";
		}
		if (!emails.resetPassword(form.token(), form.password())) {
			response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
			model.addAttribute("invalid", true);
			return "user/password-reset :: form";
		}
		Htmx.redirect(response, SecurityConfiguration.LOGIN_PAGE + "?reset");
		return "user/password-reset :: form";
	}

	/** @return why the request is refused, or null if it may go ahead */
	private String throttled(HttpServletRequest request, HttpServletResponse response) {
		try {
			throttle.checkEmailRequest(request);
			return null;
		}
		catch (ErrorResponseException ex) {
			response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
			ex.getHeaders().forEach((name, values) -> values.forEach((value) -> response.addHeader(name, value)));
			return ex.getBody().getDetail();
		}
	}

	private static String resend(Model model, String sent, String alert) {
		model.addAttribute("heading", "Confirm your email");
		model.addAttribute("action", RESEND);
		model.addAttribute("explanation",
				"Enter the email of your account, and we will send a new link to confirm it.");
		model.addAttribute("sent", sent);
		model.addAttribute("alert", alert);
		return "user/email-request";
	}

	private static String reset(Model model, String sent, String alert) {
		model.addAttribute("heading", "Reset your password");
		model.addAttribute("action", RESET);
		model.addAttribute("explanation",
				"Enter the email of your account, and we will send you a link to choose a new password.");
		model.addAttribute("sent", sent);
		model.addAttribute("alert", alert);
		return "user/email-request";
	}

	private void requireEnabled() {
		if (!emails.enabled()) {
			throw new ErrorResponseException(HttpStatus.NOT_FOUND);
		}
	}

}
