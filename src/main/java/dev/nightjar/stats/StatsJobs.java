package dev.nightjar.stats;

import java.time.Clock;
import java.util.concurrent.TimeUnit;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableConfigurationProperties(StatsProperties.class)
class StatsJobs {

	private final HourlyStats stats;

	private final Clock clock;

	StatsJobs(HourlyStats stats, Clock clock) {
		this.stats = stats;
		this.clock = clock;
	}

	/** Each batch commits on its own, so a long catch-up holds no lock for long. */
	@Scheduled(fixedDelay = 5, initialDelay = 1, timeUnit = TimeUnit.MINUTES)
	void aggregateAndPrune() {
		while (stats.aggregate(clock.instant())) {
			// Catching up after a stop.
		}
		stats.prune(clock.instant());
	}

}
