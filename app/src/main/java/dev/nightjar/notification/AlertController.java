package dev.nightjar.notification;

import java.time.Instant;

import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.UserEmails;
import dev.nightjar.web.HttpUrl;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Tag(name = "Alerts", description = "Alerts by email and to a webhook; for Telegram, see Telegram")
@RequestMapping("/api/v1/alerts")
class AlertController {

	private final EmailAlerts emailAlerts;

	private final UserEmails emails;

	private final Webhooks webhooks;

	private final WebhookPing ping;

	private final CurrentUser currentUser;

	AlertController(EmailAlerts emailAlerts, UserEmails emails, Webhooks webhooks, WebhookPing ping,
			CurrentUser currentUser) {
		this.emailAlerts = emailAlerts;
		this.emails = emails;
		this.webhooks = webhooks;
		this.ping = ping;
		this.currentUser = currentUser;
	}

	@GetMapping("/email")
	EmailSettings email() {
		return new EmailSettings(emails.enabled(), emails.enabled() && emailAlerts.enabled(currentUser.id()));
	}

	@PutMapping("/email")
	@Operation(summary = "Turn email alerts on or off", description = "They go to the account's address.")
	EmailSettings setEmail(@Valid @RequestBody EmailSettingsRequest request) {
		if (!emails.enabled()) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "This server does not send email");
		}
		emailAlerts.set(currentUser.id(), request.enabled());
		return email();
	}

	@GetMapping("/webhook")
	WebhookResponse webhook() {
		return webhooks.find(currentUser.id())
			.map(WebhookResponse::from)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No webhook is set up"));
	}

	@PutMapping("/webhook")
	@Operation(summary = "Set the webhook's address", description = """
			A new webhook gets a secret that signs every request; changing the address keeps it.""")
	WebhookResponse setWebhook(@Valid @RequestBody WebhookRequest request) {
		return WebhookResponse.from(webhooks.save(currentUser.id(), request.url()));
	}

	@PostMapping("/webhook/secret")
	@Operation(summary = "Replace the webhook's secret")
	WebhookResponse rotateSecret() {
		return webhooks.rotateSecret(currentUser.id())
			.map(WebhookResponse::from)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No webhook is set up"));
	}

	@DeleteMapping("/webhook")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void removeWebhook() {
		webhooks.remove(currentUser.id());
	}

	@PostMapping("/webhook/test")
	@Operation(summary = "Send a test event to the webhook", description = """
			Posts a `test` event at once and reports the answer. Allowed once every 10 seconds.""")
	WebhookSender.Result testWebhook() {
		return ping.send(currentUser.id());
	}

	/**
	 * @param available whether this server sends email at all
	 * @param enabled whether alerts go to the account's address
	 */
	record EmailSettings(boolean available, boolean enabled) {
	}

	record EmailSettingsRequest(@NotNull Boolean enabled) {
	}

	record WebhookRequest(@NotNull @Size(max = 2048) @HttpUrl String url) {
	}

	/**
	 * @param secret signs each request: the {@code X-Nightjar-Signature} header holds
	 * {@code sha256=} and the hex HMAC-SHA256 of the {@code X-Nightjar-Timestamp} header,
	 * a dot and the body
	 */
	record WebhookResponse(String url, String secret, Instant createdAt) {

		static WebhookResponse from(Webhooks.Webhook webhook) {
			return new WebhookResponse(webhook.url(), webhook.secret(), webhook.createdAt());
		}

	}

}
