package dev.nightjar.checker;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.apache.hc.client5.http.DnsResolver;

/**
 * Resolves names on platform threads. The system resolver is a native call that cannot
 * be interrupted and occupies the carrier of a virtual thread, so a few slow DNS servers
 * could otherwise stall every check. The calling thread stays interruptible.
 */
class OffloadingDnsResolver implements DnsResolver, AutoCloseable {

	private final DnsResolver delegate;

	private final ExecutorService executor;

	OffloadingDnsResolver(DnsResolver delegate, int threads) {
		this.delegate = delegate;
		this.executor = Executors.newFixedThreadPool(threads,
				Thread.ofPlatform().name("dns-", 0).daemon().factory());
	}

	@Override
	public InetAddress[] resolve(String host) throws UnknownHostException {
		return offload(host, () -> delegate.resolve(host));
	}

	@Override
	public String resolveCanonicalHostname(String host) throws UnknownHostException {
		return offload(host, () -> delegate.resolveCanonicalHostname(host));
	}

	private <T> T offload(String host, Callable<T> lookup) throws UnknownHostException {
		Future<T> future = executor.submit(lookup);
		try {
			return future.get();
		}
		catch (InterruptedException ex) {
			future.cancel(true);
			Thread.currentThread().interrupt();
			throw new UnknownHostException(host + ": lookup interrupted");
		}
		catch (ExecutionException ex) {
			if (ex.getCause() instanceof UnknownHostException unknownHost) {
				throw unknownHost;
			}
			throw new IllegalStateException("DNS lookup failed", ex.getCause());
		}
	}

	@Override
	public void close() {
		// Does not wait: a native lookup may hang, and the threads are daemons.
		executor.shutdownNow();
	}

}
