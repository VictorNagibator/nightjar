package dev.nightjar.checker;

import jakarta.validation.constraints.Positive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param enabled whether this instance runs scheduled checks
 * @param maxConcurrency how many checks this instance runs at once
 */
@Validated
@ConfigurationProperties("nightjar.checker")
record CheckerProperties(@DefaultValue("true") boolean enabled, @DefaultValue("100") @Positive int maxConcurrency) {
}
