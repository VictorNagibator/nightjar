package dev.nightjar.statuspage;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Counts requests for public pages per client network and minute, in memory. Each
 * instance counts its own: the limit only keeps one client from monopolising the
 * service, and does not need to be exact.
 */
@Component
class PublicRequestLimiter {

	private static final long MINUTE_MS = TimeUnit.MINUTES.toMillis(1);

	private final Map<String, Window> windows = new ConcurrentHashMap<>();

	private final StatusPageProperties properties;

	private final Clock clock;

	PublicRequestLimiter(StatusPageProperties properties, Clock clock) {
		this.properties = properties;
		this.clock = clock;
	}

	/**
	 * Counts a request.
	 * @return 0 if it may proceed, otherwise the seconds until the client may try again
	 */
	long acquire(String client) {
		long now = clock.millis();
		long minute = now / MINUTE_MS;
		Window window = windows.compute(client, (key, old) -> (old == null || old.minute() != minute)
				? new Window(minute, 1) : new Window(minute, old.requests() + 1));
		if (window.requests() <= properties.requestsPerMinute()) {
			return 0;
		}
		// Rounded up, so that a client that waits as told is let in.
		return ((minute + 1) * MINUTE_MS - now + 999) / 1000;
	}

	@Scheduled(fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
	void forgetPastMinutes() {
		long minute = clock.millis() / MINUTE_MS;
		windows.values().removeIf((window) -> window.minute() < minute);
	}

	private record Window(long minute, int requests) {
	}

}
