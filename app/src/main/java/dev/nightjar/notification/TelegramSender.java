package dev.nightjar.notification;

import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;

/** Sends alerts to the user's Telegram chat. */
@Component
class TelegramSender implements AlertSender {

	private static final Logger log = LoggerFactory.getLogger(TelegramSender.class);

	private final TelegramClient telegram;

	private final TelegramLinks links;

	TelegramSender(TelegramClient telegram, TelegramLinks links) {
		this.telegram = telegram;
		this.links = links;
	}

	@Override
	public Channel channel() {
		return Channel.TELEGRAM;
	}

	@Override
	public boolean available() {
		return telegram.isConfigured();
	}

	@Override
	public Outcome deliver(Delivery delivery) {
		Optional<Long> chat = links.chatOf(delivery.userId());
		if (chat.isEmpty()) {
			return new Outcome.Failed("Telegram was disconnected");
		}
		try {
			telegram.sendMessage(chat.get(), delivery.text());
			return new Outcome.Sent();
		}
		catch (TelegramException ex) {
			log.warn("Could not send notification {}, attempt {}. {}", delivery.id(), delivery.attempts(),
					ex.getMessage());
			if (ex.code() == 403) {
				// The user blocked the bot.
				links.unlinkChat(chat.get());
				return new Outcome.Failed(ex.getMessage());
			}
			if (ex.code() == 400) {
				return new Outcome.Failed(ex.getMessage());
			}
			// Telegram is in trouble: the rest had better wait.
			return new Outcome.Retry(ex.retryAfter(), ex.getMessage(), true);
		}
	}

}
