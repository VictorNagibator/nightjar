package dev.nightjar.user;

import java.time.Duration;

import jakarta.validation.constraints.Positive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param maxPerAddress registration attempts from one client address, or one IPv6 /64
 * network, before further ones are refused for the rest of the window
 * @param window how long attempts are counted from the first one
 */
@Validated
@ConfigurationProperties("nightjar.registration")
record RegistrationProperties(@DefaultValue("5") @Positive int maxPerAddress, @DefaultValue("1h") Duration window) {
}
