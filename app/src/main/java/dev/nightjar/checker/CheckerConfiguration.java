package dev.nightjar.checker;

import java.time.Clock;

import dev.nightjar.engine.CheckEngineConfiguration;
import dev.nightjar.engine.CheckMessages;
import dev.nightjar.engine.CheckRunner;
import dev.nightjar.monitor.Monitors;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.admin.NewTopic;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ChecksProperties.class)
class CheckerConfiguration {

	private static final String TRANSPORT = "nightjar.checks.transport";

	/** This instance checks the monitors it claims. */
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnProperty(name = TRANSPORT, havingValue = "local", matchIfMissing = true)
	@Import(CheckEngineConfiguration.class)
	static class Local {

		@Bean
		CheckScheduler checkScheduler(Monitors monitors, CheckRunner runner, CheckHistory history,
				ChecksProperties properties) {
			return new CheckScheduler(monitors, runner, history, properties.enabled());
		}

	}

	/** Checker services check the monitors this instance claims. */
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnProperty(name = TRANSPORT, havingValue = "kafka")
	static class Kafka {

		@Bean
		NewTopic checkRequestsTopic(ChecksProperties properties) {
			return TopicBuilder.name(CheckMessages.REQUESTS).partitions(properties.partitions()).build();
		}

		@Bean
		NewTopic checkReportsTopic(ChecksProperties properties) {
			return TopicBuilder.name(CheckMessages.REPORTS).partitions(properties.partitions()).build();
		}

		@Bean
		CheckDispatcher checkDispatcher(Monitors monitors, KafkaTemplate<String, String> kafka,
				ChecksProperties properties, MeterRegistry registry, Clock clock) {
			return new CheckDispatcher(monitors, kafka, properties, registry, clock);
		}

		@Bean
		CheckReportListener checkReportListener(CheckHistory history, MeterRegistry registry) {
			return new CheckReportListener(history, registry);
		}

		/**
		 * Retries a report that could not be stored, such as while the database restarts,
		 * at growing intervals for up to 15 minutes; the reports behind it wait. One that
		 * breaks a constraint is skipped at once: retrying would not help.
		 */
		@Bean
		DefaultErrorHandler checkReportErrorHandler() {
			var backOff = new ExponentialBackOff(100, 2);
			backOff.setMaxInterval(30_000);
			backOff.setMaxElapsedTime(15 * 60_000);
			var handler = new DefaultErrorHandler(backOff);
			handler.addNotRetryableExceptions(DataIntegrityViolationException.class);
			return handler;
		}

	}

}
