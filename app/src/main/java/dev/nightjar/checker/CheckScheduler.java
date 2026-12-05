package dev.nightjar.checker;

import java.util.concurrent.TimeUnit;

import dev.nightjar.engine.CheckRunner;
import dev.nightjar.engine.CheckerProperties;
import dev.nightjar.monitor.CheckTarget;
import dev.nightjar.monitor.Monitors;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Claims due monitors and checks them in this instance. */
@Component
class CheckScheduler {

	private final Monitors monitors;

	private final CheckRunner runner;

	private final CheckHistory history;

	private final boolean enabled;

	CheckScheduler(Monitors monitors, CheckRunner runner, CheckHistory history, CheckerProperties properties) {
		this.monitors = monitors;
		this.runner = runner;
		this.history = history;
		this.enabled = properties.enabled();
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
					runner.start(Checks.request(target, null), (report) -> history.record(target, report.result()));
					started++;
				}
			}
		}
		finally {
			runner.release(free - started);
		}
	}

}
