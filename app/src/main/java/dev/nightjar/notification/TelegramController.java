package dev.nightjar.notification;

import java.time.Instant;

import dev.nightjar.user.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Tag(name = "Telegram", description = "Connecting a Telegram chat for alerts")
@RequestMapping("/api/v1/telegram")
class TelegramController {

	private final TelegramLinks links;

	private final TelegramClient telegram;

	private final CurrentUser currentUser;

	TelegramController(TelegramLinks links, TelegramClient telegram, CurrentUser currentUser) {
		this.links = links;
		this.telegram = telegram;
		this.currentUser = currentUser;
	}

	@GetMapping
	LinkStatus status() {
		Instant linkedAt = links.linkedAt(currentUser.id()).orElse(null);
		return new LinkStatus(linkedAt != null, linkedAt);
	}

	/** Returns a URL that connects whoever opens it first, so it must be kept private. */
	@PostMapping("/link")
	LinkInvitation createLink() {
		if (!telegram.isConfigured()) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Telegram is not configured");
		}
		String bot;
		try {
			bot = telegram.username();
		}
		catch (TelegramException ex) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Telegram is not available", ex);
		}
		TelegramLinks.LinkToken token = links.createToken(currentUser.id());
		return new LinkInvitation("https://t.me/" + bot + "?start=" + token.value(), token.expiresAt());
	}

	@DeleteMapping
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void unlink() {
		links.unlinkUser(currentUser.id());
	}

	record LinkStatus(boolean linked, Instant linkedAt) {
	}

	record LinkInvitation(String url, Instant expiresAt) {
	}

}
