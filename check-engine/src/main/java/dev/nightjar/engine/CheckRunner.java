package dev.nightjar.engine;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs checks, each on its own virtual thread, no more at once than this instance allows.
 * A caller first reserves slots, then starts a check in each of them.
 */
public final class CheckRunner implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(CheckRunner.class);

	private final HttpChecker checker;

	private final Connectivity connectivity;

	private final CheckMetrics metrics;

	private final Clock clock;

	private final Semaphore slots;

	private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

	CheckRunner(HttpChecker checker, Connectivity connectivity, CheckMetrics metrics, Clock clock, int maxConcurrency) {
		this.checker = checker;
		this.connectivity = connectivity;
		this.metrics = metrics;
		this.clock = clock;
		this.slots = new Semaphore(maxConcurrency);
	}

	/** Reserves every free slot, without waiting; give back those not used. */
	public int reserveFree() {
		return slots.drainPermits();
	}

	/** Waits until a slot is free and reserves it. */
	public void reserve() throws InterruptedException {
		slots.acquire();
	}

	public void release(int count) {
		slots.release(count);
	}

	/**
	 * Starts a check in a reserved slot, which is freed when the check ends. Hands the
	 * result to {@code reports} unless it means nothing: when the request expired before
	 * it could start, when the check failed because our own network is down, or when
	 * connections to the site's address were all taken for too long.
	 */
	public void start(CheckRequest request, Consumer<CheckReport> reports) {
		try {
			executor.execute(() -> run(request, reports));
		}
		catch (RuntimeException ex) {
			slots.release();
			throw ex;
		}
	}

	private void run(CheckRequest request, Consumer<CheckReport> reports) {
		metrics.started();
		try {
			if (request.expired(clock.instant())) {
				log.debug("Skipping the check of monitor {}: it waited past its deadline", request.monitorId());
				metrics.expired();
				return;
			}
			long start = System.nanoTime();
			// No transaction or other resource is held during the request: sites may be slow.
			Optional<CheckResult> checked = checker.check(request);
			Duration duration = Duration.ofNanos(System.nanoTime() - start);
			if (checked.isEmpty()) {
				// Says nothing about the site: no result, as if the check had not been due.
				metrics.record("skipped", null, duration);
				return;
			}
			CheckResult result = checked.get();
			// Any response proves that our network works.
			if (!result.success() && result.httpStatus() == null && !connectivity.isOnline()) {
				log.warn("Discarding failed check of monitor {}: control hosts are unreachable too",
						request.monitorId());
				metrics.record("discarded", result.errorType(), duration);
				return;
			}
			metrics.record(result.success() ? "success" : "failure", result.errorType(), duration);
			reports.accept(new CheckReport(request, result));
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
		catch (RuntimeException ex) {
			log.error("Could not complete the check of monitor {}", request.monitorId(), ex);
		}
		finally {
			metrics.finished();
			slots.release();
		}
	}

	/**
	 * Waits for running checks to finish and hand over their results; may be called more
	 * than once.
	 */
	@Override
	public void close() throws InterruptedException {
		executor.shutdown();
		// The longest check takes twice the longest timeout.
		if (!executor.awaitTermination(65, TimeUnit.SECONDS)) {
			executor.shutdownNow();
		}
	}

}
