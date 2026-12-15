package dev.nightjar.notification;

import java.time.Duration;

/** Delivers the alerts of one channel. */
interface AlertSender {

	Channel channel();

	/** Whether this server can use the channel at all; alerts wait otherwise. */
	boolean available();

	Outcome deliver(Delivery delivery);

	sealed interface Outcome {

		record Sent() implements Outcome {
		}

		/** Trying again would not help. */
		record Failed(String reason) implements Outcome {
		}

		/**
		 * @param delay as the receiver asked, or null for the usual backoff
		 * @param pauseChannel whether the trouble is on our side or the service's, so that
		 * the channel's other alerts had better wait too, rather than one receiver's
		 */
		record Retry(Duration delay, String reason, boolean pauseChannel) implements Outcome {
		}

	}

}
