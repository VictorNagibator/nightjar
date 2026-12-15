package dev.nightjar.notification;

import dev.nightjar.user.UserEmails;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.mail.MailException;
import org.springframework.stereotype.Component;

/** Sends alerts to the account's email address. The message's first line is the subject. */
@Component
class EmailSender implements AlertSender {

	private static final Logger log = LoggerFactory.getLogger(EmailSender.class);

	private static final String FOOTER = """


			--
			You get this email because email alerts are on for your Nightjar account.
			Turn them off on the Alerts page.""";

	private final UserEmails emails;

	private final EmailAlerts settings;

	EmailSender(UserEmails emails, EmailAlerts settings) {
		this.emails = emails;
		this.settings = settings;
	}

	@Override
	public Channel channel() {
		return Channel.EMAIL;
	}

	@Override
	public boolean available() {
		return emails.enabled();
	}

	@Override
	public Outcome deliver(Delivery delivery) {
		if (!settings.enabled(delivery.userId())) {
			return new Outcome.Failed("Email alerts were turned off");
		}
		String[] lines = delivery.text().split("\n", 2);
		try {
			return emails.send(delivery.userId(), lines[0], (lines.length > 1 ? lines[1] : "") + FOOTER)
					? new Outcome.Sent() : new Outcome.Failed("The account no longer exists");
		}
		catch (MailException ex) {
			log.warn("Could not send notification {}, attempt {}. {}", delivery.id(), delivery.attempts(),
					ex.getMessage());
			// The mail server is in trouble: the rest had better wait.
			return new Outcome.Retry(null, "The mail server did not take the email", true);
		}
	}

}
