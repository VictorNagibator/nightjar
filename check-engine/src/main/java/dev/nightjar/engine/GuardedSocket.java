package dev.nightjar.engine;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.UnknownHostException;

import javax.net.ssl.SSLSocket;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SchemePortResolver;
import org.apache.hc.client5.http.impl.io.DefaultHttpClientConnectionOperator;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.io.HttpClientConnectionOperator;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.URIScheme;
import org.apache.hc.core5.http.config.RegistryBuilder;

/**
 * A socket that connects only to addresses its policy permits, and only while the
 * address has a free slot in the limiter. The check happens on the address actually
 * being connected to, after any DNS lookup, so it covers IP literals, every redirect and
 * DNS rebinding alike.
 * <p>
 * Its connection manager also records, for the check under way, the certificate of every
 * server it completes a TLS handshake with.
 */
final class GuardedSocket extends Socket {

	private final AddressPolicy policy;

	private final ConnectionLimiter limiter;

	/** Guarded by this: the address whose slot this socket holds, if any. */
	private InetAddress slot;

	GuardedSocket(AddressPolicy policy, ConnectionLimiter limiter) {
		this.policy = policy;
		this.limiter = limiter;
	}

	/**
	 * A connection manager that opens every connection through a guarded socket and
	 * records the certificates of the servers it talks TLS to in
	 * {@link ServerCertificates#CURRENT}, if bound.
	 */
	static PoolingHttpClientConnectionManagerBuilder connectionManager(AddressPolicy policy,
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
							.register(URIScheme.HTTPS.id, recording(tlsSocketStrategy))
							.build());
			}

		};
	}

	/** The handshake is complete and verified once the strategy returns the socket. */
	private static TlsSocketStrategy recording(TlsSocketStrategy strategy) {
		return (socket, target, port, attachment, context) -> {
			SSLSocket upgraded = strategy.upgrade(socket, target, port, attachment, context);
			if (ServerCertificates.CURRENT.isBound()) {
				ServerCertificates.CURRENT.get().record(target, upgraded.getSession());
			}
			return upgraded;
		};
	}

	/** {@link Socket#connect(SocketAddress)} delegates here as well. */
	@Override
	public void connect(SocketAddress endpoint, int timeout) throws IOException {
		if (!(endpoint instanceof InetSocketAddress target)) {
			throw new IOException("Unsupported address type: " + endpoint);
		}
		if (target.isUnresolved()) {
			// Socket would resolve it itself, out of the policy's sight.
			throw new UnknownHostException(target.getHostString() + ": not resolved");
		}
		InetAddress address = target.getAddress();
		if (!policy.permits(address)) {
			throw new ForbiddenAddressException(address);
		}
		acquireSlot(address);
		try {
			super.connect(endpoint, timeout);
		}
		catch (IOException | RuntimeException ex) {
			releaseSlot();
			throw ex;
		}
	}

	@Override
	public void close() throws IOException {
		try {
			super.close();
		}
		finally {
			releaseSlot();
		}
	}

	private void acquireSlot(InetAddress address) throws InterruptedIOException {
		synchronized (this) {
			if (slot != null) {
				throw new IllegalStateException("Already connected");
			}
		}
		ConnectionWait wait = ConnectionWait.CURRENT.isBound() ? ConnectionWait.CURRENT.get() : null;
		if (wait != null) {
			wait.begin();
		}
		try {
			limiter.acquire(address);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new InterruptedIOException("Interrupted while waiting for a connection slot");
		}
		finally {
			if (wait != null) {
				wait.end();
			}
		}
		synchronized (this) {
			slot = address;
		}
	}

	/** Idempotent: close may be called more than once, also after a failed connect. */
	private void releaseSlot() {
		InetAddress released;
		synchronized (this) {
			released = slot;
			slot = null;
		}
		if (released != null) {
			limiter.release(released);
		}
	}

}
