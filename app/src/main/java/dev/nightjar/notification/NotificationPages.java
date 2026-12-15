package dev.nightjar.notification;

import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.UserEmails;
import dev.nightjar.web.Htmx;
import dev.nightjar.web.PageController;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

/** Where a user chooses where alerts go: Telegram, email, a webhook. */
@PageController
class NotificationPages {

	private static final String PAGE = "notification/settings";

	private final TelegramLinks links;

	private final TelegramClient telegram;

	private final EmailAlerts emailAlerts;

	private final UserEmails emails;

	private final Webhooks webhooks;

	private final WebhookPing ping;

	private final CurrentUser currentUser;

	NotificationPages(TelegramLinks links, TelegramClient telegram, EmailAlerts emailAlerts, UserEmails emails,
			Webhooks webhooks, WebhookPing ping, CurrentUser currentUser) {
		this.links = links;
		this.telegram = telegram;
		this.emailAlerts = emailAlerts;
		this.emails = emails;
		this.webhooks = webhooks;
		this.ping = ping;
		this.currentUser = currentUser;
	}

	@GetMapping("/settings")
	String settings(Model model) {
		model.addAttribute("configured", telegram.isConfigured());
		model.addAttribute("linkedAt", links.linkedAt(currentUser.id()).orElse(null));
		addEmail(model);
		addWebhook(model);
		return PAGE;
	}

	@PostMapping("/settings/email")
	String setEmail(@RequestParam boolean enabled, Model model, HttpServletResponse response) {
		if (!emails.enabled()) {
			response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
		}
		else {
			emailAlerts.set(currentUser.id(), enabled);
		}
		addEmail(model);
		return PAGE + " :: email";
	}

	@PostMapping("/settings/webhook")
	String setWebhook(@Valid @ModelAttribute AlertController.WebhookRequest request, BindingResult binding,
			Model model, HttpServletResponse response) {
		if (binding.hasErrors()) {
			response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
			model.addAttribute("webhookError", "Enter an http or https address, without a user name or password.");
			model.addAttribute("enteredUrl", request.url());
		}
		else {
			webhooks.save(currentUser.id(), request.url());
			model.addAttribute("webhookSaved", true);
		}
		addWebhook(model);
		return PAGE + " :: webhook";
	}

	@PostMapping("/settings/webhook/secret")
	String rotateSecret(Model model) {
		webhooks.rotateSecret(currentUser.id());
		model.addAttribute("secretRotated", true);
		addWebhook(model);
		return PAGE + " :: webhook";
	}

	@PostMapping("/settings/webhook/remove")
	String removeWebhook(Model model) {
		webhooks.remove(currentUser.id());
		addWebhook(model);
		return PAGE + " :: webhook";
	}

	@PostMapping("/settings/webhook/test")
	String testWebhook(Model model, HttpServletResponse response) {
		try {
			model.addAttribute("testResult", ping.send(currentUser.id()));
		}
		catch (ResponseStatusException ex) {
			response.setStatus(ex.getStatusCode().value());
			model.addAttribute("webhookError", ex.getReason());
		}
		addWebhook(model);
		return PAGE + " :: webhook";
	}

	private void addEmail(Model model) {
		model.addAttribute("emailAvailable", emails.enabled());
		model.addAttribute("emailEnabled", emails.enabled() && emailAlerts.enabled(currentUser.id()));
	}

	private void addWebhook(Model model) {
		model.addAttribute("webhook", webhooks.find(currentUser.id()).orElse(null));
		model.addAttribute("lastDelivery", webhooks.lastDelivery(currentUser.id()).orElse(null));
	}

	/** The link connects whoever opens it first, so it is shown only to the user. */
	@PostMapping("/settings/telegram/link")
	String createLink(Model model, HttpServletResponse response) {
		try {
			String bot = telegram.username();
			TelegramLinks.LinkToken token = links.createToken(currentUser.id());
			model.addAttribute("url", "https://t.me/" + bot + "?start=" + token.value());
			model.addAttribute("expiresAt", token.expiresAt());
		}
		catch (TelegramException | IllegalStateException ex) {
			response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
			model.addAttribute("error", "Telegram cannot be reached right now. Please try again later.");
		}
		return PAGE + " :: link";
	}

	@PostMapping("/settings/telegram/unlink")
	void unlink(HttpServletResponse response) {
		links.unlinkUser(currentUser.id());
		Htmx.redirect(response, "/settings");
		response.setStatus(HttpStatus.NO_CONTENT.value());
	}

}
