package dev.nightjar.engine;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;

/**
 * Sends requests to addresses that users choose, such as webhooks, under the same rules
 * as checks: no private or otherwise special addresses, whatever the name resolves to,
 * and a few connections per address at most. Redirects are not followed, and the
 * response body is not read.
 */
public final class GuardedHttpClient implements AutoCloseable {

	private static final Timeout SOCKET_TIMEOUT = Timeout.ofSeconds(30);

	private final ExecutorService exchanges = Executors.newVirtualThreadPerTaskExecutor();

	private final CloseableHttpClient client;

	/**
	 * @param allowedNetworks networks in CIDR notation that may be reached although they
	 * are private, as in {@link CheckerProperties#allowedNetworks()}
	 * @param maxConnectionsPerAddress further requests to one address wait for a slot
	 */
	public GuardedHttpClient(List<String> allowedNetworks, int maxConnectionsPerAddress) {
		this(SystemDefaultDnsResolver.INSTANCE, new AddressPolicy(allowedNetworks), maxConnectionsPerAddress);
	}

	GuardedHttpClient(DnsResolver dnsResolver, AddressPolicy policy, int maxConnectionsPerAddress) {
		this.client = HttpClients.custom()
			.setConnectionManager(GuardedSocket.connectionManager(policy, new ConnectionLimiter(maxConnectionsPerAddress))
				.setDnsResolver(dnsResolver)
				.setDefaultConnectionConfig(ConnectionConfig.custom()
					.setConnectTimeout(SOCKET_TIMEOUT)
					.setSocketTimeout(SOCKET_TIMEOUT)
					.build())
				.build())
			.setConnectionReuseStrategy((request, response, context) -> false)
			.setUserAgent("Nightjar")
			.disableRedirectHandling()
			.disableAutomaticRetries()
			.disableCookieManagement()
			.disableAuthCaching()
			.disableContentCompression()
			.build();
	}

	/**
	 * Posts a JSON body and waits for the status line, no longer than {@code timeout} in all.
	 * @return the response's status code
	 * @throws IOException if the address cannot be reached in time, with a message fit to
	 * show the user
	 * @throws RefusedAddressException if the address may not be reached at all
	 */
	public int postJson(URI uri, Map<String, String> headers, String json, Duration timeout)
			throws IOException, InterruptedException {
		var request = new HttpPost(uri);
		headers.forEach(request::setHeader);
		request.setEntity(new StringEntity(json, ContentType.APPLICATION_JSON));
		request.setConfig(RequestConfig.custom()
			.setConnectionRequestTimeout(SOCKET_TIMEOUT)
			.setResponseTimeout(SOCKET_TIMEOUT)
			.build());
		Future<Integer> exchange = exchanges.submit(() -> {
			ClassicHttpResponse response = client.executeOpen(null, request, null);
			try {
				return response.getCode();
			}
			finally {
				// Closing alone would first read the rest of the body, however long it is.
				request.cancel();
				try {
					response.close();
				}
				catch (IOException ex) {
					// Aborted on purpose.
				}
			}
		});
		try {
			return exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
		}
		catch (TimeoutException ex) {
			throw new IOException("No response within "
					+ ((timeout.toMillis() % 1000 == 0) ? timeout.toSeconds() + " s" : timeout.toMillis() + " ms"));
		}
		catch (ExecutionException ex) {
			throw switch (ex.getCause()) {
				case ForbiddenAddressException forbidden -> new RefusedAddressException(forbidden);
				case IOException io -> new IOException(describe(io), io);
				default -> new IOException("The request failed", ex.getCause());
			};
		}
		finally {
			request.cancel();
			exchange.cancel(true);
		}
	}

	private static String describe(IOException ex) {
		return switch (ex) {
			case java.net.UnknownHostException _ -> "The host name could not be resolved";
			case javax.net.ssl.SSLException _ -> "The TLS handshake failed";
			case java.net.SocketTimeoutException _ -> "The connection timed out";
			case java.net.ConnectException _ -> "The connection was refused";
			default -> "The request failed: " + ex.getClass().getSimpleName();
		};
	}

	/** The address is private or reserved: trying again will not help. */
	public static final class RefusedAddressException extends IOException {

		private RefusedAddressException(ForbiddenAddressException cause) {
			super("The address is not allowed: it is private or reserved", cause);
		}

	}

	@Override
	public void close() throws IOException {
		exchanges.shutdownNow();
		client.close();
	}

}
