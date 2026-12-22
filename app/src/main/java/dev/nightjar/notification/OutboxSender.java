package dev.nightjar.notification;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import dev.nightjar.notification.AlertSender.Outcome;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Delivers stored alerts at least once: if the instance dies between sending a message
 * and noting it down, the message is sent again. Each channel has its own job, so that
 * a slow webhook does not hold up Telegram.
 */
@Component
class OutboxSender {

	private static final Duration MAX_BACKOFF = Duration.ofMinutes(10);

	/** An alert older than this would only confuse. */
	private static final Duration MAX_AGE = Duration.ofDays(1);

	private final Outbox outbox;

	private final TelegramSender telegram;

	private final EmailSender email;

	private final WebhookSender webhook;

	private final NotificationMetrics metrics;

	private final Clock clock;

	OutboxSender(Outbox outbox, TelegramSender telegram, EmailSender email, WebhookSender webhook,
			NotificationMetrics metrics, Clock clock) {
		this.outbox = outbox;
		this.telegram = telegram;
		this.email = email;
		this.webhook = webhook;
		this.metrics = metrics;
		this.clock = clock;
	}

	@Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
	void sendTelegram() {
		sendDue(telegram);
	}

	@Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
	void sendEmail() {
		sendDue(email);
	}

	@Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
	void sendWebhooks() {
		sendDue(webhook);
	}

	/** Every channel in turn, for tests. */
	void sendDue() {
		List.of(telegram, email, webhook).forEach(this::sendDue);
	}

	private void sendDue(AlertSender sender) {
		if (!sender.available()) {
			return;
		}
		Optional<Delivery> delivery = outbox.claim(sender.channel());
		while (delivery.isPresent() && send(sender, delivery.get())) {
			delivery = outbox.claim(sender.channel());
		}
	}

	/** Returns false if the channel is in trouble and the rest had better wait. */
	private boolean send(AlertSender sender, Delivery delivery) {
		Channel channel = delivery.channel();
		// Checked first: alerts also wait while this server is down or a channel is not set up.
		if (delivery.createdAt().plus(MAX_AGE).isBefore(clock.instant())) {
			outbox.giveUp(delivery.id(), "Waited for more than a day");
			metrics.failed(channel);
			return true;
		}
		switch (sender.deliver(delivery)) {
			case Outcome.Sent _ -> {
				outbox.markSent(delivery.id());
				metrics.sent(channel);
			}
			case Outcome.Failed failed -> {
				outbox.markFailed(delivery.id(), failed.reason());
				metrics.failed(channel);
			}
			case Outcome.Retry retry -> {
				Duration delay = (retry.delay() != null) ? retry.delay() : backoff(delivery.attempts());
				outbox.retryAt(delivery.id(), clock.instant().plus(delay), retry.reason());
				metrics.retried(channel);
				return !retry.pauseChannel();
			}
		}
		return true;
	}

	/** 5 s, 10 s, 20 s and so on. */
	static Duration backoff(int attempts) {
		Duration delay = Duration.ofSeconds(5L << Math.min(attempts - 1, 10));
		return delay.compareTo(MAX_BACKOFF) < 0 ? delay : MAX_BACKOFF;
	}

}
