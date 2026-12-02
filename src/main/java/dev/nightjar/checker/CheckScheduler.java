package dev.nightjar.checker;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import dev.nightjar.monitor.CheckTarget;
import dev.nightjar.monitor.Monitors;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Claims due monitors and checks each one on its own virtual thread. */
@Component
class CheckScheduler {

	private static final Logger log = LoggerFactory.getLogger(CheckScheduler.class);

	private final Monitors monitors;

	private final HttpChecker checker;

	private final CheckHistory history;

	private final Connectivity connectivity;

	private final boolean enabled;

	private final Semaphore slots;

	private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

	CheckScheduler(Monitors monitors, HttpChecker checker, CheckHistory history, Connectivity connectivity,
			CheckerProperties properties) {
		this.monitors = monitors;
		this.checker = checker;
		this.history = history;
		this.connectivity = connectivity;
		this.enabled = properties.enabled();
		this.slots = new Semaphore(properties.maxConcurrency());
	}

	@Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
	void pollIfEnabled() {
		if (enabled) {
			poll();
		}
	}

	/**
	 * Claims only as many monitors as can start right away. The rest stay due in the
	 * database, where another instance can take them.
	 */
	void poll() {
		int free = slots.drainPermits();
		int started = 0;
		try {
			if (free > 0) {
				for (CheckTarget target : monitors.claimDue(free)) {
					executor.execute(() -> run(target));
					started++;
				}
			}
		}
		finally {
			slots.release(free - started);
		}
	}

	private void run(CheckTarget target) {
		try {
			// No transaction during the request: slow sites must not hold connections.
			CheckResult result = checker.check(target);
			// Any response proves that our network works.
			if (!result.success() && result.httpStatus() == null && !connectivity.isOnline()) {
				log.warn("Discarding failed check of monitor {}: control hosts are unreachable too",
						target.monitorId());
				return;
			}
			history.record(target, result);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
		catch (RuntimeException ex) {
			log.error("Could not complete the check of monitor {}", target.monitorId(), ex);
		}
		finally {
			slots.release();
		}
	}

	/** Lets running checks finish, so that a deployment does not lose their results. */
	@PreDestroy
	void stop() throws InterruptedException {
		executor.shutdown();
		if (!executor.awaitTermination(35, TimeUnit.SECONDS)) {
			executor.shutdownNow();
		}
	}

}
