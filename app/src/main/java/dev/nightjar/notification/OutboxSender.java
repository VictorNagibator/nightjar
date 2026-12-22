package dev.nightjar.notification;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import dev.nightjar.notification.AlertSender.Outcome;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Delivers stored alerts at least once: if the instance dies between sending a message
 * and noting it down, the message is sent again. Each channel has its own job, so that
 * a slow webhook does not hold up Telegram. Webhooks also have a thread per user, so that
 * a slow one does not hold up those of other users.
 */
@Component
class OutboxSender {

	private static final Logger log = LoggerFactory.getLogger(OutboxSender.class);

	private static final Duration MAX_BACKOFF = Duration.ofMinutes(10);

	/** An alert older than this would only confuse. */
	private static final Duration MAX_AGE = Duration.ofDays(1);

	/** Users whose webhooks are served at once. */
	private static final int MAX_WEBHOOKS = 50;

	private final Outbox outbox;

	private final TelegramSender telegram;

	private final EmailSender email;

	private final WebhookSender webhook;

	private final NotificationMetrics metrics;

	private final Clock clock;

	/** Users whose webhook this instance is serving now. */
	private final Set<Long> beingServed = ConcurrentHashMap.newKeySet();

	private final Semaphore webhookSlots = new Semaphore(MAX_WEBHOOKS);

	private final ExecutorService webhookThreads = Executors.newVirtualThreadPerTaskExecutor();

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
		startWebhooks();
	}

	@Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
	void prune() {
		outbox.prune();
	}

	/** Starts a thread for each user with due alerts, unless one is at work for them. */
	private List<Future<?>> startWebhooks() {
		List<Future<?>> started = new ArrayList<>();
		for (long userId : outbox.usersWithDue(Channel.WEBHOOK)) {
			if (!beingServed.contains(userId) && webhookSlots.tryAcquire()) {
				beingServed.add(userId);
				started.add(webhookThreads.submit(() -> serveWebhook(userId)));
			}
		}
		return started;
	}

	private void serveWebhook(long userId) {
		try {
			Optional<Delivery> delivery = outbox.claim(Channel.WEBHOOK, userId);
			while (delivery.isPresent() && send(webhook, delivery.get()) && !webhookThreads.isShutdown()) {
				delivery = outbox.claim(Channel.WEBHOOK, userId);
			}
		}
		catch (RuntimeException ex) {
			// The lease runs out, and the alert is due again.
			log.error("Could not send the webhook alerts of user {}", userId, ex);
		}
		finally {
			beingServed.remove(userId);
			webhookSlots.release();
		}
	}

	/** Lets the requests under way finish and be noted down, or they would be sent again. */
	@PreDestroy
	void stop() throws InterruptedException {
		webhookThreads.shutdown();
		if (!webhookThreads.awaitTermination(WebhookSender.TIMEOUT.toSeconds() + 5, TimeUnit.SECONDS)) {
			webhookThreads.shutdownNow();
		}
	}

	/** Every channel in turn, waiting for all of them, for tests. */
	void sendDue() {
		sendDue(telegram);
		sendDue(email);
		for (Future<?> webhooks : startWebhooks()) {
			try {
				webhooks.get();
			}
			catch (InterruptedException | ExecutionException ex) {
				throw new IllegalStateException(ex);
			}
		}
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
