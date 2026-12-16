package dev.nightjar.notification;

import java.time.Instant;

/**
 * An alert taken from the outbox for delivery.
 * @param type DOWN, RECOVERED or CERTIFICATE
 * @param text written for the channel: a message, or JSON for a webhook
 * @param attempts including this one
 */
record Delivery(long id, Channel channel, long userId, String type, String text, int attempts, Instant createdAt) {
}
