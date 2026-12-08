package dev.nightjar.engine;

/**
 * How long one check has waited for connection slots, so that the wait is not held
 * against the site: it is our own limit, which other monitors on the same address may
 * be using up. Written by the thread that connects, read by the one that keeps time.
 */
final class ConnectionWait {

	/** The wait of the check that the current thread runs, if any. */
	static final ScopedValue<ConnectionWait> CURRENT = ScopedValue.newInstance();

	private long waitedNanos;

	/** When the current wait began, or 0 while not waiting. */
	private long waitingSince;

	synchronized void begin() {
		waitingSince = System.nanoTime();
	}

	synchronized void end() {
		if (waitingSince != 0) {
			waitedNanos += System.nanoTime() - waitingSince;
			waitingSince = 0;
		}
	}

	/** Includes a wait still going on. */
	synchronized long waitedNanos() {
		return waitedNanos + ((waitingSince != 0) ? System.nanoTime() - waitingSince : 0);
	}

}
