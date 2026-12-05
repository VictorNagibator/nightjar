package dev.nightjar.engine;

import java.util.List;

import jakarta.validation.constraints.Positive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param enabled whether this instance runs scheduled checks; the web application only,
 * as a checker service exists to run them
 * @param maxConcurrency how many checks this instance runs at once
 * @param maxConnectionsPerAddress how many of them may connect to one IP address at once;
 * the others wait, and the wait counts towards their timeout
 * @param controlHosts host:port pairs used to tell an outage of a site from one of our own
 * network; empty to skip that test
 * @param allowedNetworks networks in CIDR notation that checks may reach although they
 * are private or otherwise refused, such as {@code 10.1.0.0/16} for a self-hosted
 * instance that watches its own intranet
 */
@Validated
@ConfigurationProperties("nightjar.checker")
public record CheckerProperties(@DefaultValue("true") boolean enabled, @DefaultValue("100") @Positive int maxConcurrency,
		@DefaultValue("10") @Positive int maxConnectionsPerAddress,
		@DefaultValue({ "one.one.one.one:443", "dns.google:443" }) List<String> controlHosts,
		@DefaultValue List<String> allowedNetworks) {
}
