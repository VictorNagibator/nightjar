package dev.nightjar.checker;

import java.time.Clock;

import org.apache.hc.client5.http.SystemDefaultDnsResolver;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CheckerProperties.class)
class CheckerConfiguration {

	@Bean
	HttpChecker httpChecker(CheckerProperties properties, Clock clock) {
		return new HttpChecker(SystemDefaultDnsResolver.INSTANCE, properties.maxConcurrency(), clock);
	}

	@Configuration(proxyBeanMethods = false)
	@EnableScheduling
	@ConditionalOnProperty(name = "nightjar.checker.enabled", matchIfMissing = true)
	static class Scheduling {

	}

}
