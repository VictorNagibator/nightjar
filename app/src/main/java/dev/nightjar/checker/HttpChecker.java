package dev.nightjar.checker;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.net.ssl.SSLException;

import dev.nightjar.monitor.CheckTarget;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SchemePortResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.DefaultHttpClientConnectionOperator;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.io.HttpClientConnectionOperator;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.URIScheme;
import org.apache.hc.core5.http.config.RegistryBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Performs a single HTTP check and never takes noticeably longer than its timeout. */
class HttpChecker implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(HttpChecker.class);

	/** The largest timeout a monitor may have; the exact one is enforced per check. */
	private static final Timeout SOCKET_TIMEOUT = Timeout.ofSeconds(30);

	private final Clock clock;

	private final OffloadingDnsResolver dnsResolver;

	private final CloseableHttpClient client;

	private final ExecutorService exchanges = Executors.newVirtualThreadPerTaskExecutor();

	private final ConnectionLimiter connectionLimiter;

	HttpChecker(DnsResolver dnsResolver, AddressPolicy addressPolicy, int maxConcurrency,
			int maxConnectionsPerAddress, Clock clock) {
		this.clock = clock;
		this.connectionLimiter = new ConnectionLimiter(maxConnectionsPerAddress);
		this.dnsResolver = new OffloadingDnsResolver(dnsResolver, maxConcurrency);
		// Twice the concurrency, as a cancelled exchange may return its connection late.
		int connections = 2 * maxConcurrency;
		this.client = HttpClients.custom()
			.setConnectionManager(guardedConnectionManager(addressPolicy, this.connectionLimiter)
				.setDnsResolver(this.dnsResolver)
				.setMaxConnTotal(connections)
				.setMaxConnPerRoute(connections)
				.setDefaultConnectionConfig(ConnectionConfig.custom()
					.setConnectTimeout(SOCKET_TIMEOUT)
					.setSocketTimeout(SOCKET_TIMEOUT)
					.build())
				.build())
			// Every check must prove that a new connection can be opened.
			.setConnectionReuseStrategy((request, response, context) -> false)
			.setUserAgent("uptime-monitor/1.0")
			.disableAutomaticRetries()
			.disableCookieManagement()
			.disableAuthCaching()
			.disableContentCompression()
			.build();
	}

	/** Opens every connection through a {@link GuardedSocket}. */
	private static PoolingHttpClientConnectionManagerBuilder guardedConnectionManager(AddressPolicy policy,
			ConnectionLimiter limiter) {
		return new PoolingHttpClientConnectionManagerBuilder() {

			@Override
			protected HttpClientConnectionOperator createConnectionOperator(SchemePortResolver schemePortResolver,
					DnsResolver dnsResolver, TlsSocketStrategy tlsSocketStrategy) {
				return new DefaultHttpClientConnectionOperator((Proxy proxy) -> {
					// No proxy is configured; one would be connected to in place of the target.
					if (proxy != null && proxy.type() != Proxy.Type.DIRECT) {
						throw new IOException("Proxies are not supported");
					}
					return new GuardedSocket(policy, limiter);
				}, schemePortResolver, dnsResolver,
						RegistryBuilder.<TlsSocketStrategy>create()
							.register(URIScheme.HTTPS.id, tlsSocketStrategy)
							.build());
			}

		};
	}

	/** Connections currently open, for tests that look for leaked slots. */
	int openConnections() {
		return connectionLimiter.openConnections();
	}

	CheckResult check(CheckTarget target) throws InterruptedException {
		Instant checkedAt = clock.instant();
		HttpUriRequestBase request = new HttpUriRequestBase(target.method().name(), URI.create(target.url()));
		request.setConfig(RequestConfig.custom()
			// Someone who expects a redirect wants to see it, not its destination.
			.setRedirectsEnabled(target.expectedStatus() / 100 != 3)
			.setMaxRedirects(5)
			.setConnectionRequestTimeout(SOCKET_TIMEOUT)
			.setResponseTimeout(SOCKET_TIMEOUT)
			.build());

		// Socket timeouts restart with every byte, so the whole exchange gets a deadline.
		Future<CheckResult> exchange = exchanges.submit(() -> exchange(request, target, checkedAt));
		try {
			return exchange.get(target.timeoutMs(), TimeUnit.MILLISECONDS);
		}
		catch (TimeoutException ex) {
			return CheckResult.failure(checkedAt, CheckError.TIMEOUT);
		}
		catch (ExecutionException ex) {
			CheckError error = classify(ex.getCause());
			log.debug("Check of monitor {} failed: {}", target.monitorId(), error, ex.getCause());
			return CheckResult.failure(checkedAt, error);
		}
		finally {
			request.cancel();
			exchange.cancel(true);
		}
	}

	private CheckResult exchange(HttpUriRequestBase request, CheckTarget target, Instant checkedAt)
			throws IOException {
		long start = System.nanoTime();
		ClassicHttpResponse response = client.executeOpen(null, request, null);
		try {
			int latencyMs = (int) TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
			int status = response.getCode();
			return CheckResult.response(checkedAt, status, latencyMs, status == target.expectedStatus());
		}
		finally {
			// Closing alone would first read the rest of the body, however long it is.
			request.cancel();
			closeQuietly(response);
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
