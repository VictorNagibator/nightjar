package dev.nightjar.notification;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import dev.nightjar.notification.Outbox.Delivery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Delivers stored alerts at least once: if the instance dies between sending a message
 * and noting it down, the message is sent again.
 */
@Component
class OutboxSender {

	private static final Logger log = LoggerFactory.getLogger(OutboxSender.class);

	private static final Duration MAX_BACKOFF = Duration.ofMinutes(10);

	/** An alert older than this would only confuse. */
	private static final Duration MAX_AGE = Duration.ofDays(1);

	private final Outbox outbox;

	private final TelegramClient telegram;

	private final TelegramLinks links;

	private final NotificationMetrics metrics;

	private final Clock clock;

	OutboxSender(Outbox outbox, TelegramClient telegram, TelegramLinks links, NotificationMetrics metrics,
			Clock clock) {
		this.metrics = metrics;
		this.outbox = outbox;
		this.telegram = telegram;
		this.links = links;
		this.clock = clock;
	}

	@Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
	void sendDue() {
		if (!telegram.isConfigured()) {
			return;
		}
		Optional<Delivery> delivery = outbox.claim();
		while (delivery.isPresent() && send(delivery.get())) {
			delivery = outbox.claim();
		}
	}

	/** Returns false if Telegram is in trouble and the rest had better wait. */
	private boolean send(Delivery delivery) {
		if (delivery.chatId() == null) {
			outbox.markFailed(delivery.id(), "Telegram was disconnected");
			metrics.failed();
			return true;
		}
		try {
			telegram.sendMessage(delivery.chatId(), delivery.text());
		}
		catch (TelegramException ex) {
			return handleFailure(delivery, ex);
		}
		outbox.markSent(delivery.id());
		metrics.sent();
		return true;
	}

	private boolean handleFailure(Delivery delivery, TelegramException ex) {
		log.warn("Could not send notification {}, attempt {}. {}", delivery.id(), delivery.attempts(),
				ex.getMessage());
		Instant now = clock.instant();
		if (ex.code() == 403) {
			// The user blocked the bot.
			links.unlinkChat(delivery.chatId());
			outbox.markFailed(delivery.id(), ex.getMessage());
			metrics.failed();
			return true;
		}
		if (ex.code() == 400 || delivery.createdAt().plus(MAX_AGE).isBefore(now)) {
			outbox.markFailed(delivery.id(), ex.getMessage());
			metrics.failed();
			return true;
		}
		Duration delay = ex.retryAfter() != null ? ex.retryAfter() : backoff(delivery.attempts());
		outbox.retryAt(delivery.id(), now.plus(delay), ex.getMessage());
		metrics.retried();
		return false;
	}

	/** 5 s, 10 s, 20 s and so on. */
	static Duration backoff(int attempts) {
		Duration delay = Duration.ofSeconds(5L << Math.min(attempts - 1, 10));
		return delay.compareTo(MAX_BACKOFF) < 0 ? delay : MAX_BACKOFF;
	}

}
