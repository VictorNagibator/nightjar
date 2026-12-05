package dev.nightjar.statuspage;

import java.time.Duration;

import jakarta.validation.constraints.Positive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param maxPerUser how many status pages one user may have
 * @param cacheTtl how long a public page is served from memory before it is computed
 * again; also what browsers and proxies are told they may cache it for
 * @param requestsPerMinute how many public pages one client network may request per
 * minute from each instance
 */
@Validated
@ConfigurationProperties("nightjar.status-pages")
record StatusPageProperties(@DefaultValue("10") @Positive int maxPerUser, @DefaultValue("60s") Duration cacheTtl,
		@DefaultValue("120") @Positive int requestsPerMinute) {
}
