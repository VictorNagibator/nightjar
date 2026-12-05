package dev.nightjar.checker;

import java.time.Duration;

import jakarta.validation.constraints.Positive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param enabled whether this instance claims due monitors
 * @param transport where the claimed monitors are checked
 * @param batchSize with Kafka, how many monitors to claim at most per second
 * @param queueTimeout with Kafka, how long a request may wait for a checker; older ones
 * are skipped, since the monitor will soon be due again
 * @param partitions with Kafka, how many partitions the topics get when this application
 * creates them: as many checkers can share the requests
 */
@Validated
@ConfigurationProperties("nightjar.checks")
record ChecksProperties(@DefaultValue("true") boolean enabled, @DefaultValue("local") Transport transport,
		@DefaultValue("500") @Positive int batchSize, @DefaultValue("30s") Duration queueTimeout,
		@DefaultValue("6") @Positive int partitions) {

	enum Transport {

		/** By this instance, as a single application. */
		LOCAL,

		/** By checker services, which receive requests and send reports through Kafka. */
		KAFKA

	}

}
