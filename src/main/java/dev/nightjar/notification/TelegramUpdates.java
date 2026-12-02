package dev.nightjar.notification;

import java.util.concurrent.TimeUnit;

import dev.nightjar.notification.TelegramClient.Message;
import dev.nightjar.notification.TelegramClient.Update;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Receives messages to the bot by long polling, which needs no public address. */
@Component
class TelegramUpdates {

	private static final Logger log = LoggerFactory.getLogger(TelegramUpdates.class);

	private final TelegramClient telegram;

	private final TelegramLinks links;

	private final boolean enabled;

	/** Telegram keeps unconfirmed updates, so this need not survive a restart. */
	private long offset;

	TelegramUpdates(TelegramClient telegram, TelegramLinks links, TelegramProperties properties) {
		this.telegram = telegram;
		this.links = links;
		this.enabled = properties.configured() && properties.pollUpdates();
	}

	@Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
	void pollIfEnabled() {
		if (!enabled) {
			return;
		}
		try {
			poll();
		}
		catch (TelegramException ex) {
			if (!Thread.currentThread().isInterrupted()) {
				log.warn("Could not receive updates. {}", ex.getMessage());
			}
		}
	}

	void poll() {
		for (Update update : telegram.getUpdates(offset)) {
			// Moves on even if handling fails, or one bad message would block the rest.
			offset = update.updateId() + 1;
			try {
				handle(update.message());
			}
			catch (RuntimeException ex) {
				log.error("Could not handle Telegram update {}", update.updateId(), ex);
			}
		}
	}

	private void handle(Message message) {
		// In a group the alerts would reach people whom the user did not choose.
		if (message == null || message.text() == null || !"private".equals(message.chat().type())) {
			return;
		}
		long chatId = message.chat().id();
		String[] words = message.text().strip().split("\\s+", 2);
		switch (words[0]) {
			case "/start" -> telegram.sendMessage(chatId, start(chatId, words.length > 1 ? words[1] : null));
			case "/stop" -> {
				links.unlinkChat(chatId);
				telegram.sendMessage(chatId, "Alerts are off. Create a new link in Nightjar to turn them on again.");
			}
			default -> telegram.sendMessage(chatId, "I only send alerts. Use /stop to turn them off.");
		}
	}

	private String start(long chatId, String token) {
		if (token == null) {
			return "Create a link in Nightjar and open it to receive alerts here.";
		}
		return links.link(token, chatId) ? "Connected. Alerts about your monitors will arrive here."
				: "This link has expired or was already used. Create a new one in Nightjar.";
	}

}
