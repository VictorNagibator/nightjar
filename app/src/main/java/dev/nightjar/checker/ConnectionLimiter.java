package dev.nightjar.checker;

import java.net.InetAddress;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Bounds how many connections this instance holds open to one address, so that many
 * monitors cannot be turned into a flood against one server. Counted per address rather
 * than per host name, which wildcard DNS would make free to multiply.
 */
final class ConnectionLimiter {

	private final int maxPerAddress;

	private final Map<InetAddress, Integer> open = new HashMap<>();

	private final ReentrantLock lock = new ReentrantLock();

	private final Condition released = lock.newCondition();

	ConnectionLimiter(int maxPerAddress) {
		this.maxPerAddress = maxPerAddress;
	}

	/** Waits for a free slot. The check's deadline interrupts the wait. */
	void acquire(InetAddress address) throws InterruptedException {
		lock.lockInterruptibly();
		try {
			while (open.getOrDefault(address, 0) >= maxPerAddress) {
				released.await();
			}
			open.merge(address, 1, Integer::sum);
		}
		finally {
			lock.unlock();
		}
	}

	void release(InetAddress address) {
		lock.lock();
		try {
			open.computeIfPresent(address, (key, count) -> (count == 1) ? null : count - 1);
			released.signalAll();
		}
		finally {
			lock.unlock();
		}
	}

	int openConnections() {
		lock.lock();
		try {
			return open.values().stream().mapToInt(Integer::intValue).sum();
		}
		finally {
			lock.unlock();
		}
	}

}
