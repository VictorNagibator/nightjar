package dev.nightjar.user;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Email confirmation and password resets, on when {@code spring.mail.host} is set.
 * @param baseUrl where users reach the application, such as https://nightjar.example.com,
 * for the links in emails; never taken from a request, whose Host header anyone can set
 * @param from the sender of the emails
 * @param verifyLinkLifetime how long a link to confirm an address works
 * @param resetLinkLifetime how long a link to choose a new password works
 * @param resendInterval how long before another email of the same kind goes to an address
 */
@Validated
@ConfigurationProperties("nightjar.mail")
record MailProperties(URI baseUrl, @DefaultValue("Nightjar <nightjar@localhost>") String from,
		@DefaultValue("24h") Duration verifyLinkLifetime, @DefaultValue("1h") Duration resetLinkLifetime,
		@DefaultValue("2m") Duration resendInterval) {
}
