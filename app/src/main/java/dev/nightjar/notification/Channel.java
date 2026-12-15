package dev.nightjar.notification;

/** Where an alert goes. Each channel has its own queue in the outbox. */
enum Channel {

	TELEGRAM, EMAIL, WEBHOOK

}
