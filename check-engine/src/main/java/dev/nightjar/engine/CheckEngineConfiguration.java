package dev.nightjar.engine;

import java.time.Clock;

import io.micrometer.core.instrument.MeterRegistry;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Imported by each application that runs checks: provides a {@link CheckRunner}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CheckerProperties.class)
public class CheckEngineConfiguration {

	@Bean
	HttpChecker httpChecker(CheckerProperties properties, Clock clock) {
		return new HttpChecker(SystemDefaultDnsResolver.INSTANCE, new AddressPolicy(properties.allowedNetworks()),
				properties.maxConcurrency(), properties.maxConnectionsPerAddress(), clock);
	}

	@Bean
	Connectivity connectivity(CheckerProperties properties) {
		return new Connectivity(properties.controlHosts());
	}

	@Bean
	CheckRunner checkRunner(HttpChecker checker, Connectivity connectivity, MeterRegistry registry,
			CheckerProperties properties, Clock clock) {
		return new CheckRunner(checker, connectivity, new CheckMetrics(registry, properties.maxConcurrency()), clock,
				properties.maxConcurrency());
	}

}
