package dev.nightjar;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Tests switch scheduling off and trigger the jobs themselves. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "nightjar.scheduling.enabled", matchIfMissing = true)
class SchedulingConfiguration {

	/**
	 * With virtual threads Spring Boot would provide a scheduler that runs all fixed-delay
	 * jobs on one thread, where a slow job delays the others.
	 */
	@Bean
	ThreadPoolTaskScheduler taskScheduler() {
		ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
		scheduler.setPoolSize(4);
		scheduler.setThreadNamePrefix("scheduler-");
		return scheduler;
	}

}
