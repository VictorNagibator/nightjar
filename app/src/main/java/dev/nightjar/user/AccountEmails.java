package dev.nightjar.user;

import java.util.concurrent.Executor;

import dev.nightjar.user.EmailTokens.Purpose;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Confirming an email address and resetting a forgotten password, through links sent by
 * email. Asking for a link never reveals whether an address has an account: requests
 * about unknown addresses get the same answer and send nothing, and the account is
 * looked up and the message sent after the answer, so that its timing tells nothing
 * either. Registration does reveal a taken address, which its rate limit slows down.
 */
@Service
class AccountEmails {

	private static final Logger logger = LoggerFactory.getLogger(AccountEmails.class);

	private final UserAccounts accounts;

	private final EmailTokens tokens;

	private final AccountMail mail;

	private final MailProperties properties;

	private final LoginThrottle throttle;

	private final Executor background;

	AccountEmails(UserAccounts accounts, EmailTokens tokens, AccountMail mail, MailProperties properties,
			LoginThrottle throttle, @Qualifier("applicationTaskExecutor") Executor background) {
		this.accounts = accounts;
		this.tokens = tokens;
		this.mail = mail;
		this.properties = properties;
		this.throttle = throttle;
		this.background = background;
	}

	boolean enabled() {
		return mail.enabled();
	}

	/** Sends a link to confirm the address of a new account. */
	void sendVerification(long userId, String email) {
		if (!mail.enabled()) {
			return;
		}
		tokens.issue(userId, Purpose.VERIFY, properties.verifyLinkLifetime(), properties.resendInterval())
			.ifPresent((token) -> {
				if (!mail.sendVerification(email, token)) {
					tokens.revoke(userId, Purpose.VERIFY);
				}
			});
	}

	/**
	 * Sends a new link, in the background, if the address belongs to an account that
	 * awaits confirmation.
	 */
	void resendVerification(String email) {
		inBackground(() -> accounts.findByEmail(email)
			.filter((account) -> !account.verified())
			.ifPresent((account) -> sendVerification(account.id(), account.email())));
	}

	/** @return false if the link is unknown, used or expired */
	@Transactional
	boolean verify(String token) {
		return tokens.consume(token, Purpose.VERIFY).flatMap(accounts::markVerified).isPresent();
	}

	/**
	 * Sends a link to choose a new password, in the background, if the address belongs to
	 * an account.
	 */
	void requestPasswordReset(String email) {
		if (!mail.enabled()) {
			return;
		}
		inBackground(() -> accounts.findByEmail(email)
			.ifPresent((account) -> tokens
				.issue(account.id(), Purpose.RESET, properties.resetLinkLifetime(), properties.resendInterval())
				.ifPresent((token) -> {
					if (!mail.sendPasswordReset(account.email(), token)) {
						tokens.revoke(account.id(), Purpose.RESET);
					}
				})));
	}

	private void inBackground(Runnable task) {
		background.execute(() -> {
			try {
				task.run();
			}
			catch (RuntimeException ex) {
				logger.warn("Could not send an account email", ex);
			}
		});
	}

	/**
	 * Sets the new password. The link arrived at the address, which confirms it too, and
	 * lifts the lockout that someone else's guesses may have caused.
	 * @return false if the link is unknown, used or expired
	 */
	@Transactional
	boolean resetPassword(String token, String password) {
		return tokens.consume(token, Purpose.RESET).map((userId) -> {
			throttle.forgetEmail(accounts.changePassword(userId, password));
			accounts.markVerified(userId);
			return true;
		}).orElse(false);
	}

}
