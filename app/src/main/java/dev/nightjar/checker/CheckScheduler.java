package dev.nightjar.checker;

import java.util.concurrent.TimeUnit;

import dev.nightjar.engine.CheckRunner;
import dev.nightjar.monitor.CheckTarget;
import dev.nightjar.monitor.Monitors;

import jakarta.annotation.PreDestroy;

import org.springframework.scheduling.annotation.Scheduled;

/** Claims due monitors and checks them in this instance. */
class CheckScheduler {

	private final Monitors monitors;

	private final CheckRunner runner;

	private final CheckHistory history;

	private final boolean enabled;

	CheckScheduler(Monitors monitors, CheckRunner runner, CheckHistory history, boolean enabled) {
		this.monitors = monitors;
		this.runner = runner;
		this.history = history;
		this.enabled = enabled;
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
		int free = runner.reserveFree();
		int started = 0;
		try {
			if (free > 0) {
				for (CheckTarget target : monitors.claimDue(free)) {
					// Handed over even if starting fails: the runner then frees the slot itself.
					started++;
					runner.start(Checks.request(target, null), (report) -> history.record(target, report.result()));
				}
			}
		}
		finally {
			runner.release(free - started);
		}
	}

	/**
	 * Lets running checks finish and store their results before the database goes away,
	 * so that a deployment does not lose them.
	 */
	@PreDestroy
	void stop() throws InterruptedException {
		runner.close();
	}

}
