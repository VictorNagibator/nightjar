package dev.nightjar.checker;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.sun.net.httpserver.HttpServer;
import dev.nightjar.monitor.CheckMethod;
import dev.nightjar.monitor.CheckTarget;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;

@Timeout(20)
class HttpCheckerTests {

	private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();

	private final CountDownLatch testFinished = new CountDownLatch(1);

	private final HttpChecker checker = new HttpChecker(new SystemDefaultDnsResolver() {
		@Override
		public InetAddress[] resolve(String host) throws UnknownHostException {
			return switch (host) {
				case "unknown.test" -> throw new UnknownHostException(host);
				case "slow-dns.test" -> {
					awaitUninterruptibly();
					yield new InetAddress[] { LOOPBACK };
				}
				default -> new InetAddress[] { LOOPBACK };
			};
		}
	}, 4, Clock.systemUTC());

	private HttpServer server;

	@BeforeEach
	void startServer() throws IOException {
		server = HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
		respond("/ok", 200, null);
		respond("/broken", 500, null);
		respond("/moved", 302, "/ok");
		respond("/loop", 302, "/loop");
		server.start();
	}

	@AfterEach
	void stop() throws IOException {
		testFinished.countDown();
		checker.close();
		server.stop(0);
	}

	@Test
	void succeedsOnExpectedStatus() throws Exception {
		CheckResult result = check("/ok", 200);

		assertThat(result.success()).isTrue();
		assertThat(result.httpStatus()).isEqualTo(200);
		assertThat(result.latencyMs()).isNotNegative();
		assertThat(result.errorType()).isNull();
	}

	@Test
	void failsOnUnexpectedStatus() throws Exception {
		CheckResult result = check("/broken", 200);

		assertThat(result.success()).isFalse();
		assertThat(result.httpStatus()).isEqualTo(500);
		assertThat(result.errorType()).isEqualTo(CheckError.UNEXPECTED_STATUS);
	}

	@Test
	void followsRedirectsUnlessOneIsExpected() throws Exception {
		assertThat(check("/moved", 200).httpStatus()).isEqualTo(200);
		assertThat(check("/moved", 302).httpStatus()).isEqualTo(302);
	}

	@Test
	void givesUpOnRedirectLoop() throws Exception {
		assertThat(check("/loop", 200).errorType()).isEqualTo(CheckError.OTHER);
	}

	@Test
	void reportsUnknownHost() throws Exception {
		assertThat(checkUrl("http://unknown.test/", 5_000).errorType()).isEqualTo(CheckError.DNS);
	}

	@Test
	void reportsRefusedConnection() throws Exception {
		int port = server.getAddress().getPort();
		server.stop(0);

		assertThat(checkUrl("http://site.test:" + port, 5_000).errorType()).isEqualTo(CheckError.CONNECT);
	}

	@Test
	void reportsFailedTlsHandshake() throws Exception {
		try (ServerSocket plain = serve("not tls at all\r\n\r\n", "")) {
			assertThat(checkUrl("https://site.test:" + plain.getLocalPort(), 5_000).errorType())
				.isEqualTo(CheckError.TLS);
		}
	}

	@Test
	void enforcesDeadlineOnTricklingHeaders() throws Exception {
		try (ServerSocket trickling = serve("HTTP/1.1 200 OK\r\nX-Slow: ", "a")) {
			assertTimesOut("http://site.test:" + trickling.getLocalPort());
		}
	}

	@Test
	void enforcesDeadlineOnHangingDns() throws Exception {
		assertTimesOut("http://slow-dns.test/");
	}

	@Test
	void doesNotWaitForEndlessBody() throws Exception {
		try (ServerSocket endless = serve("HTTP/1.1 200 OK\r\nContent-Length: 1000000000\r\n\r\n", "a")) {
			long start = System.nanoTime();

			CheckResult result = checkUrl("http://site.test:" + endless.getLocalPort(), 10_000);

			assertThat(result.success()).isTrue();
			assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
		}
	}

	private void assertTimesOut(String url) throws InterruptedException {
		long start = System.nanoTime();

		assertThat(checkUrl(url, 500).errorType()).isEqualTo(CheckError.TIMEOUT);
		assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofMillis(450),
				Duration.ofSeconds(5));
	}

	private CheckResult check(String path, int expectedStatus) throws InterruptedException {
		String url = "http://site.test:" + server.getAddress().getPort() + path;
		return checker.check(new CheckTarget(1, url, CheckMethod.GET, 5_000, expectedStatus));
	}

	private CheckResult checkUrl(String url, int timeoutMs) throws InterruptedException {
		return checker.check(new CheckTarget(1, url, CheckMethod.GET, timeoutMs, 200));
	}

	private void respond(String path, int status, String location) {
		server.createContext(path, exchange -> {
			if (location != null) {
				exchange.getResponseHeaders().add("Location", location);
			}
			exchange.sendResponseHeaders(status, -1);
			exchange.close();
		});
	}

	/** Sends the start to one client, then keeps sending the filler every 50 ms. */
	private ServerSocket serve(String start, String filler) throws IOException {
		ServerSocket serverSocket = new ServerSocket(0, 1, LOOPBACK);
		Thread.startVirtualThread(() -> {
			try (Socket socket = serverSocket.accept()) {
				OutputStream out = socket.getOutputStream();
				out.write(start.getBytes(US_ASCII));
				while (!testFinished.await(50, TimeUnit.MILLISECONDS)) {
					out.write(filler.getBytes(US_ASCII));
				}
			}
			catch (IOException | InterruptedException ex) {
				// The client hung up, as expected.
			}
		});
		return serverSocket;
	}

	/** Like a native lookup, ignores interruption. */
	private void awaitUninterruptibly() {
		while (true) {
			try {
				testFinished.await();
				return;
			}
			catch (InterruptedException ex) {
				// Keep waiting.
			}
		}
	}

}
