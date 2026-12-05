package dev.nightjar.notification;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class TelegramClientTests {

	private static final String SECRET = "123:secret";

	@Test
	void neverRevealsTheTokenInErrors() throws IOException {
		int closedPort;
		try (ServerSocket socket = new ServerSocket(0)) {
			closedPort = socket.getLocalPort();
		}
		URI api = URI.create("http://127.0.0.1:" + closedPort);

		for (String token : new String[] { SECRET, SECRET + " malformed" }) {
			TelegramProperties properties = new TelegramProperties(token, api, true);

			assertThat(properties.toString()).doesNotContain(SECRET);
			assertThatExceptionOfType(TelegramException.class)
				.isThrownBy(() -> new TelegramClient(properties).sendMessage(1, "Hi"))
				.withNoCause()
				.satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(SECRET));
		}
	}

	@Test
	void backsOffExponentiallyUpToALimit() {
		assertThat(OutboxSender.backoff(1)).isEqualTo(Duration.ofSeconds(5));
		assertThat(OutboxSender.backoff(3)).isEqualTo(Duration.ofSeconds(20));
		assertThat(OutboxSender.backoff(1_000)).isEqualTo(Duration.ofMinutes(10));
	}

}
