package dev.nightjar.notification;

import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.UserEmails;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Tag(name = "Alerts", description = "Alerts by email; for Telegram, see Telegram")
@RequestMapping("/api/v1/alerts")
class AlertController {

	private final EmailAlerts emailAlerts;

	private final UserEmails emails;

	private final CurrentUser currentUser;

	AlertController(EmailAlerts emailAlerts, UserEmails emails, CurrentUser currentUser) {
		this.emailAlerts = emailAlerts;
		this.emails = emails;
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

	/**
	 * @param available whether this server sends email at all
	 * @param enabled whether alerts go to the account's address
	 */
	record EmailSettings(boolean available, boolean enabled) {
	}

	record EmailSettingsRequest(@NotNull Boolean enabled) {
	}

}
