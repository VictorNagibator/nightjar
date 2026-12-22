package dev.nightjar.notification;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

import dev.nightjar.engine.GuardedHttpClient;
import dev.nightjar.web.AsciiUrl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;

/**
 * Posts alerts to the user's webhook, signed with its secret. A receiver that fails is
 * retried with backoff; it does not hold up the alerts of other users.
 */
@Component
class WebhookSender implements AlertSender {

	private static final Logger log = LoggerFactory.getLogger(WebhookSender.class);

	static final Duration TIMEOUT = Duration.ofSeconds(10);

	private final Webhooks webhooks;

	private final GuardedHttpClient http;

	private final Clock clock;

	WebhookSender(Webhooks webhooks, GuardedHttpClient http, Clock clock) {
		this.webhooks = webhooks;
		this.http = http;
		this.clock = clock;
	}

	@Override
	public Channel channel() {
		return Channel.WEBHOOK;
	}

	@Override
	public boolean available() {
		return true;
	}

	@Override
	public Outcome deliver(Delivery delivery) {
		Optional<Webhooks.Webhook> webhook = webhooks.find(delivery.userId());
		if (webhook.isEmpty()) {
			return new Outcome.Failed("The webhook was removed");
		}
		Result result = post(webhook.get(), event(delivery.type()), String.valueOf(delivery.id()), delivery.text());
		if (result.delivered()) {
			return new Outcome.Sent();
		}
		log.debug("Could not deliver notification {} to a webhook, attempt {}: {}", delivery.id(),
				delivery.attempts(), result.error());
		return result.retryable() ? new Outcome.Retry(null, result.error(), false) : new Outcome.Failed(result.error());
	}

	/**
	 * Posts one request.
	 * @param deliveryId the same for every attempt at one alert, so that the receiver can
	 * drop repeats: delivery is at least once
	 */
	Result post(Webhooks.Webhook webhook, String event, String deliveryId, String body) {
		long timestamp = clock.instant().getEpochSecond();
		Map<String, String> headers = Map.of("X-Nightjar-Event", event, "X-Nightjar-Delivery", deliveryId,
				"X-Nightjar-Timestamp", String.valueOf(timestamp), "X-Nightjar-Signature",
				Webhooks.signature(webhook.secret(), timestamp, body));
		try {
			int status = http.postJson(URI.create(AsciiUrl.of(webhook.url())), headers, body, TIMEOUT);
			if (status / 100 == 2) {
				return new Result(true, status, null, false);
			}
			// Asking again will not change the answer, unless it says to wait.
			boolean retryable = status >= 500 || status == 408 || status == 429;
			return new Result(false, status, "The webhook answered " + status, retryable);
		}
		catch (GuardedHttpClient.RefusedAddressException ex) {
			return new Result(false, null, ex.getMessage(), false);
		}
		catch (IOException ex) {
			return new Result(false, null, ex.getMessage(), true);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return new Result(false, null, "Interrupted", true);
		}
	}

	static String event(String type) {
		return switch (type) {
			case "DOWN" -> "monitor.down";
			case "RECOVERED" -> "monitor.recovered";
			case "CERTIFICATE" -> "certificate.expiring";
			default -> throw new IllegalArgumentException(type);
		};
	}

	/**
	 * @param status the receiver's answer, or null if there was none
	 * @param error why it was not delivered, fit to show the user
	 */
	record Result(boolean delivered, Integer status, String error, boolean retryable) {
	}

}
