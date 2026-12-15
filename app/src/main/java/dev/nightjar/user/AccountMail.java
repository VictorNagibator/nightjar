package dev.nightjar.user;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/** Writes and sends the emails about an account. Off unless a mail server is set up. */
@Component
class AccountMail implements UserEmails {

	private static final Logger log = LoggerFactory.getLogger(AccountMail.class);

	private final MailSender sender;

	private final MailProperties properties;

	private final JdbcClient jdbc;

	AccountMail(ObjectProvider<MailSender> sender, MailProperties properties, JdbcClient jdbc) {
		this.sender = sender.getIfAvailable();
		this.properties = properties;
		this.jdbc = jdbc;
		if (this.sender != null && properties.baseUrl() == null) {
			throw new IllegalStateException(
					"Set nightjar.mail.base-url to the address users reach the application at, for the links in emails");
		}
	}

	@Override
	public boolean enabled() {
		return sender != null;
	}

	@Override
	public boolean send(long userId, String subject, String text) {
		if (sender == null) {
			throw new IllegalStateException("No mail server is set up");
		}
		Optional<String> to = jdbc.sql("SELECT email FROM users WHERE id = ?").param(userId).query(String.class).optional();
		if (to.isEmpty()) {
			return false;
		}
		sender.send(message(to.get(), subject, text));
		return true;
	}

	/** @return false if the mail server did not take the email */
	boolean sendVerification(String to, String token) {
		return send(to, "Confirm your email for Nightjar", """
				Someone, probably you, created a Nightjar account with this address.

				To confirm it, open this link:

				%s

				The link works once, for %s. If you did not create the account, ignore this
				email: nothing else will be sent.
				""".formatted(link("/verify-email", token), describe(properties.verifyLinkLifetime())));
	}

	/** @return false if the mail server did not take the email */
	boolean sendPasswordReset(String to, String token) {
		return send(to, "Choose a new Nightjar password", """
				Someone, probably you, asked to reset the password of the Nightjar account
				with this address.

				To choose a new password, open this link:

				%s

				The link works once, for %s. If you did not ask for it, ignore this email:
				your password stays as it is.
				""".formatted(link("/password-reset/confirm", token), describe(properties.resetLinkLifetime())));
	}

	private String link(String path, String token) {
		URI base = properties.baseUrl();
		return UriComponentsBuilder.fromUri(base)
			.path(path)
			.queryParam("token", token)
			.build()
			.toUriString();
	}

	private SimpleMailMessage message(String to, String subject, String text) {
		var message = new SimpleMailMessage();
		message.setFrom(properties.from());
		message.setTo(to);
		message.setSubject(subject);
		message.setText(text);
		return message;
	}

	private boolean send(String to, String subject, String text) {
		try {
			sender.send(message(to, subject, text));
			return true;
		}
		catch (MailException ex) {
			log.warn("Could not send \"{}\": {}", subject, ex.getMessage());
			return false;
		}
	}

	private static String describe(Duration duration) {
		return (duration.toHours() >= 1 && duration.toMinutesPart() == 0)
				? duration.toHours() + (duration.toHours() == 1 ? " hour" : " hours")
				: duration.toMinutes() + " minutes";
	}

}
