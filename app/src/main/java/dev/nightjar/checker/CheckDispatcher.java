package dev.nightjar.checker;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import dev.nightjar.engine.CheckMessages;
import dev.nightjar.engine.CheckRequest;
import dev.nightjar.monitor.CheckTarget;
import dev.nightjar.monitor.Monitors;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Claims due monitors and sends a request to check each of them to Kafka, where any
 * checker can take it. A request that cannot be sent is lost, like a check whose instance
 * dies: the monitor is due again after its interval, and the gap shows as unwatched time.
 */
class CheckDispatcher {

	private static final Logger log = LoggerFactory.getLogger(CheckDispatcher.class);

	/** Longer than the producer's delivery timeout, which ends each send first. */
	private static final Duration SEND_WAIT = Duration.ofSeconds(15);

	private final Monitors monitors;

	private final KafkaTemplate<String, String> kafka;

	private final ChecksProperties properties;

	private final Clock clock;

	private final Counter sent;

	private final Counter failed;

	CheckDispatcher(Monitors monitors, KafkaTemplate<String, String> kafka, ChecksProperties properties,
			MeterRegistry registry, Clock clock) {
		this.monitors = monitors;
		this.kafka = kafka;
		this.properties = properties;
		this.clock = clock;
		this.sent = requests(registry, "sent");
		this.failed = requests(registry, "failed");
	}

	private static Counter requests(MeterRegistry registry, String result) {
		return Counter.builder("nightjar.checks.requests")
			.description("Requests to check a monitor sent to checkers, by result")
			.tag("result", result)
			.register(registry);
	}

	@Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
	void dispatchIfEnabled() throws InterruptedException {
		if (properties.enabled()) {
			dispatch();
		}
	}

	/** @return how many requests were sent */
	int dispatch() throws InterruptedException {
		List<CheckTarget> targets = monitors.claimDue(properties.batchSize());
		if (targets.isEmpty()) {
			return 0;
		}
		Instant deadline = clock.instant().plus(properties.queueTimeout());
		List<CompletableFuture<?>> sends = new ArrayList<>(targets.size());
		try {
			for (CheckTarget target : targets) {
				CheckRequest request = Checks.request(target, deadline);
				sends.add(kafka.send(CheckMessages.REQUESTS, CheckMessages.key(request.monitorId()),
						CheckMessages.write(request)));
			}
		}
		catch (RuntimeException ex) {
			// Kafka is unreachable: the next sends would wait just as long and fail too.
			log.warn("Could not send check requests: {}", ex.getMessage());
		}
		int delivered = delivered(sends);
		sent.increment(delivered);
		failed.increment(targets.size() - delivered);
		if (delivered < targets.size()) {
			log.warn("Sent {} of {} check requests; the other monitors go unchecked until due again", delivered,
					targets.size());
		}
		return delivered;
	}

	private static int delivered(List<CompletableFuture<?>> sends) throws InterruptedException {
		long waitUntil = System.nanoTime() + SEND_WAIT.toNanos();
		int delivered = 0;
		for (CompletableFuture<?> send : sends) {
			try {
				send.get(Math.max(0, waitUntil - System.nanoTime()), TimeUnit.NANOSECONDS);
				delivered++;
			}
			catch (ExecutionException | TimeoutException ex) {
				log.debug("A check request was not delivered", ex);
			}
		}
		return delivered;
	}

}
