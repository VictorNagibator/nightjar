package dev.nightjar.checker;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Tells whether our own network works, so that losing it does not look like an outage of
 * every monitored site. Control hosts are given by name, which covers DNS as well.
 */
class Connectivity implements AutoCloseable {

	private static final int TIMEOUT_MS = 3_000;

	private static final long CACHE_NANOS = Duration.ofSeconds(5).toNanos();

	private final List<InetSocketAddress> controlHosts;

	/** Platform threads, because a DNS lookup would block the carrier of a virtual one. */
	private final ExecutorService executor = Executors
		.newCachedThreadPool(Thread.ofPlatform().name("connectivity-", 0).daemon().factory());

	private boolean online;

	private Long testedAt;

	Connectivity(List<String> controlHosts) {
		this.controlHosts = controlHosts.stream().map(Connectivity::parse).toList();
	}

	/** Many checks fail at once when the network is down, so they share one answer. */
	synchronized boolean isOnline() {
		if (controlHosts.isEmpty()) {
			return true;
		}
		if (testedAt == null || System.nanoTime() - testedAt > CACHE_NANOS) {
			online = isAnyReachable();
			testedAt = System.nanoTime();
		}
		return online;
	}

	private boolean isAnyReachable() {
		List<CompletableFuture<Boolean>> attempts = controlHosts.stream()
			.map(host -> CompletableFuture.supplyAsync(() -> isReachable(host), executor)
				// Connecting has its own timeout, a DNS lookup does not.
				.completeOnTimeout(false, TIMEOUT_MS, TimeUnit.MILLISECONDS))
			.toList();
		return attempts.stream().anyMatch(CompletableFuture::join);
	}

	private static boolean isReachable(InetSocketAddress host) {
		try (Socket socket = new Socket()) {
			socket.connect(new InetSocketAddress(host.getHostString(), host.getPort()), TIMEOUT_MS);
			return true;
		}
		catch (IOException ex) {
			return false;
		}
	}

	private static InetSocketAddress parse(String host) {
		int colon = host.lastIndexOf(':');
		if (colon < 1) {
			throw new IllegalArgumentException("Control host must look like host:port, but was " + host);
		}
		return InetSocketAddress.createUnresolved(host.substring(0, colon),
				Integer.parseInt(host.substring(colon + 1)));
	}

	@Override
	public void close() {
		executor.shutdownNow();
	}

}
