package dev.nightjar.notification;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param token bot token; without it nothing is sent or received
 * @param pollUpdates whether this instance receives messages to the bot. Telegram allows
 * only one receiver per bot.
 */
@ConfigurationProperties("nightjar.telegram")
record TelegramProperties(@DefaultValue("") String token, @DefaultValue("https://api.telegram.org") URI apiUrl,
		@DefaultValue("true") boolean pollUpdates) {

	boolean configured() {
		return !token.isBlank();
	}

	/** Leaves out the token. */
	@Override
	public String toString() {
		return "TelegramProperties[configured=" + configured() + ", apiUrl=" + apiUrl + ", pollUpdates=" + pollUpdates
				+ "]";
	}

}
