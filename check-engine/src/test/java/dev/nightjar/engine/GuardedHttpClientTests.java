package dev.nightjar.engine;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIOException;

@Timeout(20)
class GuardedHttpClientTests {

	private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();

	private final CountDownLatch testFinished = new CountDownLatch(1);

	private final AtomicReference<String> received = new AtomicReference<>();

	private HttpServer server;

	private GuardedHttpClient client;

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
		server.createContext("/hook", (exchange) -> {
			received.set(exchange.getRequestHeaders().getFirst("X-Test") + " "
					+ exchange.getRequestHeaders().getFirst("Content-Type") + " "
					+ new String(exchange.getRequestBody().readAllBytes(), UTF_8));
			exchange.sendResponseHeaders(204, -1);
			exchange.close();
		});
		server.createContext("/moved", (exchange) -> {
			exchange.getResponseHeaders().set("Location", "/hook");
			exchange.sendResponseHeaders(302, -1);
			exchange.close();
		});
		server.createContext("/hold", (exchange) -> {
			try {
				testFinished.await();
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		});
		server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
		server.start();
		client = new GuardedHttpClient(SystemDefaultDnsResolver.INSTANCE, new AddressPolicy(List.of("127.0.0.0/8")),
				2);
	}

	@AfterEach
	void stop() throws IOException {
		testFinished.countDown();
		client.close();
		server.stop(0);
	}

	@Test
	void postsJsonWithHeaders() throws Exception {
		int status = client.postJson(uri("/hook"), Map.of("X-Test", "yes"), "{\"a\":1}", Duration.ofSeconds(5));

		assertThat(status).isEqualTo(204);
		assertThat(received.get()).isEqualTo("yes application/json; charset=UTF-8 {\"a\":1}");
	}

	@Test
	void doesNotFollowRedirects() throws Exception {
		assertThat(client.postJson(uri("/moved"), Map.of(), "{}", Duration.ofSeconds(5))).isEqualTo(302);
		assertThat(received.get()).isNull();
	}

	@Test
	void refusesPrivateAddresses() {
		try (var strict = new GuardedHttpClient(List.of(), 2)) {
			assertThatExceptionOfType(GuardedHttpClient.RefusedAddressException.class)
				.isThrownBy(() -> strict.postJson(uri("/hook"), Map.of(), "{}", Duration.ofSeconds(5)))
				.withMessage("The address is not allowed: it is private or reserved");
		}
		catch (IOException ex) {
			throw new AssertionError(ex);
		}
		assertThat(received.get()).isNull();
	}

	@Test
	void givesUpAtTheTimeout() {
		long start = System.nanoTime();

		assertThatIOException().isThrownBy(() -> client.postJson(uri("/hold"), Map.of(), "{}", Duration.ofMillis(500)))
			.withMessage("No response within 500 ms");
		assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
	}

	private URI uri(String path) {
		return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
	}

}
