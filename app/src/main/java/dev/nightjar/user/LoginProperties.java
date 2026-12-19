package dev.nightjar.user;

import java.time.Duration;

import jakarta.validation.constraints.Positive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param maxFailuresPerEmail failed logins to one email before it is refused for the rest
 * of the window, whatever the password; also the limit on wrong codes of one user's second
 * factor
 * @param maxFailuresPerAddress the same for one client address, or one IPv6 /64 network
 * @param failureWindow how long failures are counted from the first one
 */
@Validated
@ConfigurationProperties("nightjar.login")
record LoginProperties(@DefaultValue("5") @Positive int maxFailuresPerEmail,
		@DefaultValue("20") @Positive int maxFailuresPerAddress, @DefaultValue("15m") Duration failureWindow) {
}
