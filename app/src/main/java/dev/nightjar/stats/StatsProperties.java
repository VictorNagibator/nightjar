package dev.nightjar.stats;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param checkRetention how long individual check results are kept
 * @param hourlyRetention how long hourly statistics are kept, and incidents that are over
 * @param aggregationDelay how long after its end an hour is aggregated: results of
 * checks that started within the hour may still be arriving
 */
@Validated
@ConfigurationProperties("nightjar.stats")
record StatsProperties(@DefaultValue("30d") Duration checkRetention, @DefaultValue("400d") Duration hourlyRetention,
		@DefaultValue("5m") Duration aggregationDelay) {
}
