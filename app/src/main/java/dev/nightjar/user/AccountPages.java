package dev.nightjar.user;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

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

/** Pages for visitors. The login form posts to the API, see {@link SecurityConfiguration}. */
@PageController
class AccountPages {

	private final UserAccounts accounts;

	private final RegistrationThrottle throttle;

	private final AccountEmails emails;

	AccountPages(UserAccounts accounts, RegistrationThrottle throttle, AccountEmails emails) {
		this.accounts = accounts;
		this.throttle = throttle;
		this.emails = emails;
	}

	@GetMapping(SecurityConfiguration.LOGIN_PAGE)
	String login(Model model) {
		model.addAttribute("mailEnabled", emails.enabled());
		return "user/login";
	}

	@GetMapping("/register")
	String register() {
		return "user/register";
	}

	/** Answers htmx with the form and its errors, or sends it on to sign in. */
	@PostMapping("/register")
	String register(@Valid @ModelAttribute("form") RegisterRequest form, BindingResult binding,
			HttpServletRequest request, HttpServletResponse response, Model model) {
		if (binding.hasErrors()) {
			Map<String, String> errors = new LinkedHashMap<>();
			binding.getFieldErrors().forEach((error) -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
			return form(model, response, HttpStatus.UNPROCESSABLE_CONTENT, errors, null);
		}
		try {
			throttle.check(request);
		}
		catch (ErrorResponseException ex) {
			ex.getHeaders().forEach((name, values) -> values.forEach((value) -> response.addHeader(name, value)));
			return form(model, response, HttpStatus.TOO_MANY_REQUESTS, Map.of(), ex.getBody().getDetail());
		}
		Optional<Long> id = accounts.register(form.email(), form.password(), form.zone(), !emails.enabled());
		if (id.isEmpty()) {
			return form(model, response, HttpStatus.CONFLICT, Map.of("email", "This email is already registered"),
					null);
		}
		emails.sendVerification(id.get(), form.email());
		Htmx.redirect(response, SecurityConfiguration.LOGIN_PAGE + (emails.enabled() ? "?confirm" : "?registered"));
		return form(model, response, HttpStatus.OK, Map.of(), null);
	}

	private static String form(Model model, HttpServletResponse response, HttpStatus status,
			Map<String, String> errors, String alert) {
		response.setStatus(status.value());
		model.addAttribute("errors", errors);
		model.addAttribute("alert", alert);
		return "user/register :: form";
	}

}
