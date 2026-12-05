package dev.nightjar.worker;

import java.time.Clock;

import dev.nightjar.engine.CheckEngineConfiguration;
import dev.nightjar.engine.CheckMessages;
import org.apache.kafka.clients.admin.NewTopic;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.config.TopicBuilder;

/**
 * A checker service: takes requests to check a monitor from Kafka and sends back the
 * results. It reaches untrusted addresses, so it has no database and no secrets.
 */
@SpringBootApplication
@Import(CheckEngineConfiguration.class)
public class CheckerApplication {

	public static void main(String[] args) {
		SpringApplication.run(CheckerApplication.class, args);
	}

	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

	// Declared here too, as a checker may start before the web application.

	@Bean
	NewTopic checkRequestsTopic(@Value("${nightjar.checks.partitions:6}") int partitions) {
		return TopicBuilder.name(CheckMessages.REQUESTS).partitions(partitions).build();
	}

	@Bean
	NewTopic checkReportsTopic(@Value("${nightjar.checks.partitions:6}") int partitions) {
		return TopicBuilder.name(CheckMessages.REPORTS).partitions(partitions).build();
	}

}
