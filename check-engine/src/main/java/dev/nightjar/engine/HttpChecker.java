package dev.nightjar.engine;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.net.ssl.SSLException;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Performs a single HTTP check, which never takes noticeably longer than twice its
 * timeout: once for the site, once at most for waiting on our own connection limit.
 */
class HttpChecker implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(HttpChecker.class);

	/** The largest timeout a monitor may have; the exact one is enforced per check. */
	private static final Timeout SOCKET_TIMEOUT = Timeout.ofSeconds(30);

	/** Tells the owner of a site who is asking, as good bots do. */
	static final String USER_AGENT = "Nightjar (+https://github.com/VictorNagibator/nightjar)";

	private final Clock clock;

	private final OffloadingDnsResolver dnsResolver;

	private final CloseableHttpClient client;

	private final ExecutorService exchanges = Executors.newVirtualThreadPerTaskExecutor();

	private final ConnectionLimiter connectionLimiter;

	HttpChecker(DnsResolver dnsResolver, AddressPolicy addressPolicy, int maxConcurrency,
			int maxConnectionsPerAddress, Clock clock) {
		this(dnsResolver, addressPolicy, maxConcurrency, maxConnectionsPerAddress, clock, null);
	}

	/** @param tlsStrategy how to set up TLS, or null for the default: the JDK's trust store */
	HttpChecker(DnsResolver dnsResolver, AddressPolicy addressPolicy, int maxConcurrency,
			int maxConnectionsPerAddress, Clock clock, TlsSocketStrategy tlsStrategy) {
		this.clock = clock;
		this.connectionLimiter = new ConnectionLimiter(maxConnectionsPerAddress);
		this.dnsResolver = new OffloadingDnsResolver(dnsResolver, maxConcurrency);
		// Twice the concurrency, as a cancelled exchange may return its connection late.
		int connections = 2 * maxConcurrency;
		PoolingHttpClientConnectionManagerBuilder connectionManager = GuardedSocket
			.connectionManager(addressPolicy, this.connectionLimiter)
			.setDnsResolver(this.dnsResolver)
			.setMaxConnTotal(connections)
			.setMaxConnPerRoute(connections)
			.setDefaultConnectionConfig(ConnectionConfig.custom()
				.setConnectTimeout(SOCKET_TIMEOUT)
				.setSocketTimeout(SOCKET_TIMEOUT)
				.build());
		if (tlsStrategy != null) {
			connectionManager.setTlsSocketStrategy(tlsStrategy);
		}
		this.client = HttpClients.custom()
			.setConnectionManager(connectionManager.build())
			// Every check must prove that a new connection can be opened.
			.setConnectionReuseStrategy((request, response, context) -> false)
			.setUserAgent(USER_AGENT)
			.disableAutomaticRetries()
			.disableCookieManagement()
			.disableAuthCaching()
			.disableContentCompression()
			.build();
	}

	/** Connections currently open, for tests that look for leaked slots. */
	int openConnections() {
		return connectionLimiter.openConnections();
	}

	/**
	 * Gives the site its whole timeout, not counting the time spent waiting for a
	 * connection slot, but takes no longer than twice the timeout in all.
	 * @return empty if the check could not be made: the site did not get its time
	 * because connections to its address were all taken
	 */
	Optional<CheckResult> check(CheckRequest target) throws InterruptedException {
		Instant checkedAt = clock.instant();
		HttpUriRequestBase request = new HttpUriRequestBase(target.method(), URI.create(target.url()));
		request.setConfig(RequestConfig.custom()
			// Someone who expects a redirect wants to see it, not its destination.
			.setRedirectsEnabled(target.expectedStatus() / 100 != 3)
			.setMaxRedirects(5)
			.setConnectionRequestTimeout(SOCKET_TIMEOUT)
			.setResponseTimeout(SOCKET_TIMEOUT)
			.build());

		long start = System.nanoTime();
		long timeout = TimeUnit.MILLISECONDS.toNanos(target.timeoutMs());
		ConnectionWait wait = new ConnectionWait();
		ServerCertificates certificates = new ServerCertificates();
		// Socket timeouts restart with every byte, so the whole exchange gets a deadline.
		Future<CheckResult> exchange = exchanges.submit(() -> ScopedValue.where(ConnectionWait.CURRENT, wait)
			.where(ServerCertificates.CURRENT, certificates)
			.call(() -> exchange(request, target, checkedAt, wait, certificates)));
		try {
			long deadline = start + timeout;
			while (true) {
				try {
					return Optional.of(exchange.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS));
				}
				catch (TimeoutException ex) {
					long waited = wait.waitedNanos();
					if (waited > timeout) {
						log.debug("Could not check monitor {}: connections to its address were taken",
								target.monitorId());
						return Optional.empty();
					}
					deadline = start + timeout + waited;
					if (deadline - System.nanoTime() <= 0) {
						return Optional.of(CheckResult.failure(checkedAt, CheckError.TIMEOUT));
					}
				}
			}
		}
		catch (ExecutionException ex) {
			CheckError error = classify(ex.getCause());
			log.debug("Check of monitor {} failed: {}", target.monitorId(), error, ex.getCause());
			return Optional.of(CheckResult.failure(checkedAt, error));
		}
		finally {
			request.cancel();
			exchange.cancel(true);
		}
	}

	private CheckResult exchange(HttpUriRequestBase request, CheckRequest target, Instant checkedAt,
			ConnectionWait wait, ServerCertificates certificates) throws IOException {
		long start = System.nanoTime();
		ClassicHttpResponse response = client.executeOpen(null, request, null);
		try {
			long elapsed = System.nanoTime() - start - wait.waitedNanos();
			int latencyMs = (int) TimeUnit.NANOSECONDS.toMillis(Math.max(0, elapsed));
			int status = response.getCode();
			if (status != target.expectedStatus() || !target.readsBody()) {
				return CheckResult.response(checkedAt, status, latencyMs, status == target.expectedStatus(),
						certificates.first());
			}
			// Read after the latency was taken: it measures the server, not the page's size.
			CheckError bodyError = checkBody(response, target);
			return bodyError == null ? CheckResult.response(checkedAt, status, latencyMs, true, certificates.first())
					: CheckResult.unexpectedBody(checkedAt, status, latencyMs, bodyError, certificates.first());
		}
		finally {
			// Closing alone would first read the rest of the body, however long it is.
			request.cancel();
			closeQuietly(response);
		}
	}

	/**
	 * Searches the start of the body, decoded with the charset that the response declares,
	 * UTF-8 if none. Reading it counts against the check's timeout.
	 * @return null if the body passed
	 */
	private static CheckError checkBody(ClassicHttpResponse response, CheckRequest target) throws IOException {
		String body = "";
		HttpEntity entity = response.getEntity();
		if (entity != null) {
			Charset charset = charset(entity.getContentType());
			try (InputStream in = entity.getContent()) {
				body = new String(in.readNBytes(CheckRequest.MAX_BODY_BYTES), charset);
			}
		}
		if (target.expectedText() != null && !body.contains(target.expectedText())) {
			return CheckError.TEXT_MISSING;
		}
		if (target.forbiddenText() != null && body.contains(target.forbiddenText())) {
			return CheckError.TEXT_FOUND;
		}
		return null;
	}

	private static Charset charset(String contentType) {
		try {
			ContentType type = ContentType.parseLenient(contentType);
			Charset charset = type != null ? type.getCharset() : null;
			return charset != null ? charset : StandardCharsets.UTF_8;
		}
		catch (IllegalArgumentException ex) {
			// An unknown or malformed charset name.
			return StandardCharsets.UTF_8;
		}
	}

	private static void closeQuietly(ClassicHttpResponse response) {
		try {
			response.close();
		}
		catch (IOException ex) {
			log.trace("Ignoring failure to close an aborted response", ex);
		}
	}

	private static CheckError classify(Throwable failure) {
		return switch (failure) {
			case ForbiddenAddressException _ -> CheckError.FORBIDDEN_ADDRESS;
			case UnknownHostException _ -> CheckError.DNS;
			case SSLException _ -> CheckError.TLS;
			// Includes HttpClient's ConnectTimeoutException.
			case SocketTimeoutException _ -> CheckError.TIMEOUT;
			case ConnectException _ -> CheckError.CONNECT;
			case NoRouteToHostException _ -> CheckError.CONNECT;
			default -> CheckError.OTHER;
		};
	}

	@Override
	public void close() throws IOException {
		exchanges.shutdownNow();
		client.close();
		dnsResolver.close();
	}

}
