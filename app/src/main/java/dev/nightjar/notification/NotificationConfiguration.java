package dev.nightjar.notification;

import java.util.List;

import dev.nightjar.engine.GuardedHttpClient;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TelegramProperties.class)
class NotificationConfiguration {

	/**
	 * Webhooks are addresses that users choose, like monitors: the same networks are
	 * refused, and the same exceptions allowed.
	 */
	@Bean
	GuardedHttpClient webhookHttpClient(Environment environment) {
		List<String> allowedNetworks = Binder.get(environment)
			.bind("nightjar.checker.allowed-networks", Bindable.listOf(String.class))
			.orElse(List.of());
		return new GuardedHttpClient(allowedNetworks, 2);
	}

}
