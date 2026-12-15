package dev.nightjar.notification;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Sends a test event to a user's webhook at once, so that they can see their receiver
 * work. Limited per user on each instance, so that nobody uses us to flood an address.
 */
@Component
class WebhookPing {

	static final Duration INTERVAL = Duration.ofSeconds(10);

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final Map<Long, Instant> lastPings = new ConcurrentHashMap<>();

	private final Webhooks webhooks;

	private final WebhookSender sender;

	private final Clock clock;

	WebhookPing(Webhooks webhooks, WebhookSender sender, Clock clock) {
		this.webhooks = webhooks;
		this.sender = sender;
		this.clock = clock;
	}

	WebhookSender.Result send(long userId) {
		Webhooks.Webhook webhook = webhooks.find(userId)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No webhook is set up"));
		Instant now = clock.instant();
		// Keeps the earlier time while it is recent: then this request is refused.
		Instant granted = lastPings.merge(userId, now, (last, next) -> last.plus(INTERVAL).isAfter(next) ? last : next);
		if (granted != now) {
			throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
					"Wait %d seconds between test events".formatted(INTERVAL.toSeconds()));
		}
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("event", "test");
		body.put("text", "A test event from Nightjar");
		return sender.post(webhook, "test", UUID.randomUUID().toString(), JSON.writeValueAsString(body));
	}

	/** For tests, which share one context. */
	void forgetAll() {
		lastPings.clear();
	}

	@Scheduled(fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
	void forgetOld() {
		Instant cutoff = clock.instant().minus(INTERVAL);
		lastPings.values().removeIf((last) -> last.isBefore(cutoff));
	}

}
