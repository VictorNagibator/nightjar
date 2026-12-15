package dev.nightjar.user;

/** Sends emails to users at their account's address, if this server sends email. */
public interface UserEmails {

	/** Whether a mail server is set up. */
	boolean enabled();

	/**
	 * @return false if the user no longer exists
	 * @throws org.springframework.mail.MailException if the mail server did not take it
	 * @throws IllegalStateException if this server sends no email
	 */
	boolean send(long userId, String subject, String text);

}
