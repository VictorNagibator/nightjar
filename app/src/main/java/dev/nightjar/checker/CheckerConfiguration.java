package dev.nightjar.checker;

import java.time.Clock;

import org.apache.hc.client5.http.SystemDefaultDnsResolver;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CheckerProperties.class)
class CheckerConfiguration {

	@Bean
	HttpChecker httpChecker(CheckerProperties properties, Clock clock) {
		return new HttpChecker(SystemDefaultDnsResolver.INSTANCE, new AddressPolicy(properties.allowedNetworks()),
				properties.maxConcurrency(), properties.maxConnectionsPerAddress(), clock);
	}

	@Bean
	Connectivity connectivity(CheckerProperties properties) {
		return new Connectivity(properties.controlHosts());
	}

}
