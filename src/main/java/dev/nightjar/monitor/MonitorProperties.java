package dev.nightjar.monitor;

import jakarta.validation.constraints.Positive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param maxPerUser how many monitors one user may have; with the minimum interval of a
 * minute this also bounds the requests a user can make us send
 */
@Validated
@ConfigurationProperties("nightjar.monitors")
record MonitorProperties(@DefaultValue("50") @Positive int maxPerUser) {
}
