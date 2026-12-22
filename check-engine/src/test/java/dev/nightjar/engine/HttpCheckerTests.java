package dev.nightjar.engine;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.UnknownHostException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Timeout(20)
class HttpCheckerTests {

	private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();

	private static final char[] KEY_STORE_PASSWORD = "changeit".toCharArray();

	private final CountDownLatch testFinished = new CountDownLatch(1);

	/** Test servers listen on loopback, which checks may not reach by default. */
	private static final AddressPolicy LOOPBACK_ALLOWED = new AddressPolicy(List.of("127.0.0.0/8", "::1/128"));

	/** Resolves IP literals as usual and the names below as stated. */
	private final DnsResolver resolver = new SystemDefaultDnsResolver() {
		@Override
		public InetAddress[] resolve(String host) throws UnknownHostException {
			return switch (host) {
				case "site.test", "other.test" -> new InetAddress[] { LOOPBACK };
				case "intranet.test" -> new InetAddress[] { InetAddress.getByName("10.0.0.1") };
				case "unknown.test" -> throw new UnknownHostException(host);
				case "slow-dns.test" -> {
					awaitUninterruptibly();
					yield new InetAddress[] { LOOPBACK };
				}
				default -> super.resolve(host);
			};
		}
	};

	/** One connection per address: a slot that is not released would stall the next check. */
	private final HttpChecker checker = new HttpChecker(resolver, LOOPBACK_ALLOWED, 4, 1, Clock.systemUTC());

	private final AtomicInteger requests = new AtomicInteger();

	private final AtomicInteger concurrent = new AtomicInteger();

	private final AtomicInteger maxConcurrent = new AtomicInteger();

	private HttpServer server;

	@BeforeEach
	void startServer() throws IOException {
		server = HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
		respond("/ok", 200, null);
		respond("/broken", 500, null);
		respond("/moved", 302, "/ok");
		respond("/loop", 302, "/loop");
		respond("/to-metadata", 302, "http://169.254.169.254/latest/meta-data/");
		page("/page", 200, "text/html; charset=utf-8", "<h1>Всё работает</h1>".getBytes(UTF_8));
		page("/latin1", 200, "text/plain; charset=ISO-8859-1", "café open".getBytes(ISO_8859_1));
		page("/maintenance", 200, "text/html", "<p>Down for maintenance</p>".getBytes(UTF_8));
		page("/error-page", 500, "text/html", "<p>Всё работает</p>".getBytes(UTF_8));
		byte[] large = new byte[CheckRequest.MAX_BODY_BYTES + 100];
		Arrays.fill(large, (byte) 'a');
		System.arraycopy("late".getBytes(US_ASCII), 0, large, large.length - 4, 4);
		page("/large", 200, "text/plain", large);
		server.createContext("/hold", exchange -> {
			sleep(900);
			exchange.sendResponseHeaders(200, -1);
			exchange.close();
		});
		server.createContext("/slow", exchange -> {
			int inside = concurrent.incrementAndGet();
			maxConcurrent.accumulateAndGet(inside, Math::max);
			sleep(300);
			concurrent.decrementAndGet();
			exchange.sendResponseHeaders(200, -1);
			exchange.close();
		});
		// One thread per request, so that the server itself does not serialize them.
		server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		server.start();
	}

	@AfterEach
	void stop() throws IOException {
		testFinished.countDown();
		await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(checker.openConnections()).isZero());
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
	void saysWhoIsAsking() throws Exception {
		AtomicReference<String> userAgent = new AtomicReference<>();
		server.createContext("/agent", exchange -> {
			userAgent.set(exchange.getRequestHeaders().getFirst("User-Agent"));
			exchange.sendResponseHeaders(200, -1);
			exchange.close();
		});

		check("/agent", 200);

		assertThat(userAgent.get()).startsWith("Nightjar (+https://");
	}

	@Test
	void failsOnUnexpectedStatus() throws Exception {
		CheckResult result = check("/broken", 200);

		assertThat(result.success()).isFalse();
		assertThat(result.httpStatus()).isEqualTo(500);
		assertThat(result.errorType()).isEqualTo(CheckError.UNEXPECTED_STATUS);
	}

	@Test
	void succeedsWhenTheBodyContainsTheExpectedText() throws Exception {
		CheckResult result = checkText("/page", "Всё работает", null);

		assertThat(result.success()).isTrue();
		assertThat(result.errorType()).isNull();
	}

	@Test
	void decodesTheBodyWithItsDeclaredCharset() throws Exception {
		assertThat(checkText("/latin1", "café", null).success()).isTrue();
	}

	@Test
	void failsWhenTheExpectedTextIsMissing() throws Exception {
		CheckResult result = checkText("/maintenance", "Всё работает", null);

		assertThat(result.success()).isFalse();
		assertThat(result.httpStatus()).isEqualTo(200);
		assertThat(result.latencyMs()).isNotNull();
		assertThat(result.errorType()).isEqualTo(CheckError.TEXT_MISSING);
		assertThat(result.describeFailure()).isEqualTo("The expected text is missing from the response");
	}

	@Test
	void failsWhenTheBodyContainsTheForbiddenText() throws Exception {
		assertThat(checkText("/page", null, "maintenance").success()).isTrue();

		CheckResult result = checkText("/maintenance", null, "maintenance");

		assertThat(result.success()).isFalse();
		assertThat(result.errorType()).isEqualTo(CheckError.TEXT_FOUND);
	}

	@Test
	void checksBothTextsAtOnce() throws Exception {
		assertThat(checkText("/page", "работает", "maintenance").success()).isTrue();
		assertThat(checkText("/maintenance", "maintenance", "Down").errorType()).isEqualTo(CheckError.TEXT_FOUND);
	}

	@Test
	void reportsTheStatusBeforeTheBody() throws Exception {
		assertThat(checkText("/error-page", "Всё работает", null).errorType()).isEqualTo(CheckError.UNEXPECTED_STATUS);
	}

	@Test
	void searchesOnlyTheStartOfALargeBody() throws Exception {
		assertThat(checkText("/large", "aaaa", null).success()).isTrue();
		assertThat(checkText("/large", "late", null).errorType()).isEqualTo(CheckError.TEXT_MISSING);
	}

	@Test
	void anEmptyBodyLacksAnyText() throws Exception {
		assertThat(checkText("/ok", "anything", null).errorType()).isEqualTo(CheckError.TEXT_MISSING);
		assertThat(checkText("/ok", null, "anything").success()).isTrue();
	}

	@Test
	void timesOutWhileTheBodyIsStillComing() throws Exception {
		try (ServerSocket trickling = serve("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\nstart", "x")) {
			String url = "http://site.test:" + trickling.getLocalPort() + "/";

			CheckResult result = checker.check(new CheckRequest(1, url, "GET", 500, 200, "never", null, null))
				.orElseThrow();

			assertThat(result.errorType()).isEqualTo(CheckError.TIMEOUT);
		}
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
	void refusesLoopbackUnlessAllowed() throws Exception {
		try (HttpChecker strict = new HttpChecker(resolver, new AddressPolicy(List.of()), 4, 1, Clock.systemUTC())) {
			String url = "http://site.test:" + server.getAddress().getPort() + "/ok";

			CheckResult result = strict.check(new CheckRequest(1, url, "GET", 5_000, 200)).orElseThrow();

			assertThat(result.errorType()).isEqualTo(CheckError.FORBIDDEN_ADDRESS);
			assertThat(requests).hasValue(0);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "http://10.0.0.1/", "http://169.254.169.254/latest/meta-data/", "http://[fd00::1]/",
			"http://[::ffff:192.168.0.1]/", "http://[64:ff9b::a00:1]/", "http://0.0.0.0/", "http://intranet.test/" })
	void refusesForbiddenAddresses(String url) throws Exception {
		assertThat(checkUrl(url, 5_000).errorType()).isEqualTo(CheckError.FORBIDDEN_ADDRESS);
	}

	@Test
	void refusesRedirectToForbiddenAddress() throws Exception {
		assertThat(check("/to-metadata", 200).errorType()).isEqualTo(CheckError.FORBIDDEN_ADDRESS);
	}

	@Test
	void limitsConnectionsPerAddress() throws Exception {
		Future<CheckResult> first = Executors.newVirtualThreadPerTaskExecutor().submit(() -> check("/slow", 200));
		CheckResult second = check("/slow", 200);

		assertThat(first.get().success()).isTrue();
		assertThat(second.success()).isTrue();
		assertThat(maxConcurrent).hasValue(1);
	}

	/** Our own limit is not the site's fault: another check holding the slot costs nothing. */
	@Test
	void doesNotCountTheWaitForAConnectionSlot() throws Exception {
		Future<CheckResult> holder = Executors.newVirtualThreadPerTaskExecutor()
			.submit(() -> checkUrl("http://site.test:" + server.getAddress().getPort() + "/hold", 5_000));
		await().atMost(Duration.ofSeconds(5)).until(() -> checker.openConnections() == 1);

		// Waits about 900 ms for the slot, then gets the whole second for the site's 300.
		CheckResult result = checkUrl("http://site.test:" + server.getAddress().getPort() + "/slow", 1_000);

		assertThat(result.success()).isTrue();
		assertThat(result.latencyMs()).isLessThan(800);
		assertThat(holder.get().success()).isTrue();
	}

	/** A site whose address others keep busy is not reported as down: it was not checked. */
	@Test
	void skipsACheckThatCannotGetAConnectionSlotInTime() throws Exception {
		try (ServerSocket trickling = serve("HTTP/1.1 200 OK\r\nX-Slow: ", "a")) {
			Executors.newVirtualThreadPerTaskExecutor()
				.submit(() -> checkUrl("http://site.test:" + trickling.getLocalPort(), 3_000));
			await().atMost(Duration.ofSeconds(5)).until(() -> checker.openConnections() == 1);
			long start = System.nanoTime();

			Optional<CheckResult> result = checker
				.check(new CheckRequest(1, "http://site.test:" + server.getAddress().getPort() + "/ok", "GET", 500, 200));

			assertThat(result).isEmpty();
			assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofMillis(450),
					Duration.ofSeconds(2));
		}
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

	@Test
	void reportsNoCertificateWithoutTls() throws Exception {
		assertThat(check("/ok", 200).certificate()).isNull();
	}

	@Test
	void reportsTheCertificateOfTheServer() throws Exception {
		KeyStore site = keyStore("site");
		HttpsServer https = httpsServer(site, 200, null);
		try (HttpChecker tlsChecker = tlsChecker(site)) {
			String url = "https://site.test:" + https.getAddress().getPort() + "/";

			CheckResult result = tlsChecker.check(new CheckRequest(1, url, "GET", 5_000, 200)).orElseThrow();

			assertThat(result.success()).isTrue();
			assertThat(result.certificate()).isEqualTo(expiry("site.test", site));
		}
		finally {
			https.stop(0);
		}
	}

	@Test
	void reportsTheCertificateAlsoOnUnexpectedStatus() throws Exception {
		KeyStore site = keyStore("site");
		HttpsServer https = httpsServer(site, 503, null);
		try (HttpChecker tlsChecker = tlsChecker(site)) {
			String url = "https://site.test:" + https.getAddress().getPort() + "/";

			CheckResult result = tlsChecker.check(new CheckRequest(1, url, "GET", 5_000, 200)).orElseThrow();

			assertThat(result.errorType()).isEqualTo(CheckError.UNEXPECTED_STATUS);
			assertThat(result.certificate()).isEqualTo(expiry("site.test", site));
		}
		finally {
			https.stop(0);
		}
	}

	@Test
	void reportsTheCertificateThatExpiresFirstAcrossRedirects() throws Exception {
		KeyStore site = keyStore("site");
		KeyStore other = keyStore("other");
		HttpsServer target = httpsServer(site, 200, null);
		HttpsServer start = httpsServer(other, 302, "https://site.test:" + target.getAddress().getPort() + "/");
		try (HttpChecker tlsChecker = tlsChecker(site, other)) {
			String url = "https://other.test:" + start.getAddress().getPort() + "/";

			CheckResult result = tlsChecker.check(new CheckRequest(1, url, "GET", 5_000, 200)).orElseThrow();

			assertThat(result.success()).isTrue();
			// The test certificate of other.test, met first, expires long before that of site.test.
			assertThat(result.certificate()).isEqualTo(expiry("other.test", other));
		}
		finally {
			start.stop(0);
			target.stop(0);
		}
	}

	private HttpChecker tlsChecker(KeyStore... trusted) throws Exception {
		KeyStore trustStore = KeyStore.getInstance("PKCS12");
		trustStore.load(null, null);
		for (KeyStore store : trusted) {
			String alias = store.aliases().nextElement();
			trustStore.setCertificateEntry(alias, store.getCertificate(alias));
		}
		TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		trust.init(trustStore);
		SSLContext context = SSLContext.getInstance("TLS");
		context.init(null, trust.getTrustManagers(), null);
		return new HttpChecker(resolver, LOOPBACK_ALLOWED, 4, 1, Clock.systemUTC(),
				new DefaultClientTlsStrategy(context));
	}

	private static HttpsServer httpsServer(KeyStore keyStore, int status, String location) throws Exception {
		KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
		keys.init(keyStore, KEY_STORE_PASSWORD);
		SSLContext context = SSLContext.getInstance("TLS");
		context.init(keys.getKeyManagers(), null, null);
		HttpsServer https = HttpsServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
		https.setHttpsConfigurator(new HttpsConfigurator(context));
		https.createContext("/", exchange -> {
			if (location != null) {
				exchange.getResponseHeaders().add("Location", location);
			}
			exchange.sendResponseHeaders(status, -1);
			exchange.close();
		});
		https.start();
		return https;
	}

	/** Self-signed test certificates made with keytool, for site.test and other.test. */
	private static KeyStore keyStore(String name) throws IOException, GeneralSecurityException {
		KeyStore keyStore = KeyStore.getInstance("PKCS12");
		try (InputStream in = HttpCheckerTests.class.getResourceAsStream("/tls/" + name + ".p12")) {
			keyStore.load(in, KEY_STORE_PASSWORD);
		}
		return keyStore;
	}

	private static CertificateExpiry expiry(String host, KeyStore keyStore) throws GeneralSecurityException {
		X509Certificate certificate = (X509Certificate) keyStore.getCertificate(keyStore.aliases().nextElement());
		return new CertificateExpiry(host, certificate.getNotAfter().toInstant());
	}

	private CheckResult check(String path, int expectedStatus) throws InterruptedException {
		String url = "http://site.test:" + server.getAddress().getPort() + path;
		return checker.check(new CheckRequest(1, url, "GET", 5_000, expectedStatus)).orElseThrow();
	}

	private CheckResult checkText(String path, String expectedText, String forbiddenText)
			throws InterruptedException {
		String url = "http://site.test:" + server.getAddress().getPort() + path;
		return checker.check(new CheckRequest(1, url, "GET", 5_000, 200, expectedText, forbiddenText, null))
			.orElseThrow();
	}

	private CheckResult checkUrl(String url, int timeoutMs) throws InterruptedException {
		return checker.check(new CheckRequest(1, url, "GET", timeoutMs, 200)).orElseThrow();
	}

	private void respond(String path, int status, String location) {
		server.createContext(path, exchange -> {
			requests.incrementAndGet();
			if (location != null) {
				exchange.getResponseHeaders().add("Location", location);
			}
			exchange.sendResponseHeaders(status, -1);
			exchange.close();
		});
	}

	private void page(String path, int status, String contentType, byte[] body) {
		server.createContext(path, exchange -> {
			exchange.getResponseHeaders().add("Content-Type", contentType);
			exchange.sendResponseHeaders(status, body.length);
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(body);
			}
			catch (IOException ex) {
				// The checker stops reading a large body early.
			}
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

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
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
