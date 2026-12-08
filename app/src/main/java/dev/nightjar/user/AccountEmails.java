package dev.nightjar.user;

import dev.nightjar.user.EmailTokens.Purpose;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Confirming an email address and resetting a forgotten password, through links sent by
 * email. Whether an address has an account is never revealed: requests about unknown
 * addresses get the same answer and send nothing.
 */
@Service
class AccountEmails {

	private final UserAccounts accounts;

	private final EmailTokens tokens;

	private final AccountMail mail;

	private final MailProperties properties;

	private final LoginThrottle throttle;

	AccountEmails(UserAccounts accounts, EmailTokens tokens, AccountMail mail, MailProperties properties,
			LoginThrottle throttle) {
		this.accounts = accounts;
		this.tokens = tokens;
		this.mail = mail;
		this.properties = properties;
		this.throttle = throttle;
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

	/** Sends a new link if the address belongs to an account that awaits confirmation. */
	void resendVerification(String email) {
		accounts.findByEmail(email)
			.filter((account) -> !account.verified())
			.ifPresent((account) -> sendVerification(account.id(), account.email()));
	}

	/** @return false if the link is unknown, used or expired */
	@Transactional
	boolean verify(String token) {
		return tokens.consume(token, Purpose.VERIFY).flatMap(accounts::markVerified).isPresent();
	}

	/** Sends a link to choose a new password if the address belongs to an account. */
	void requestPasswordReset(String email) {
		if (!mail.enabled()) {
			return;
		}
		accounts.findByEmail(email)
			.ifPresent((account) -> tokens
				.issue(account.id(), Purpose.RESET, properties.resetLinkLifetime(), properties.resendInterval())
				.ifPresent((token) -> {
					if (!mail.sendPasswordReset(account.email(), token)) {
						tokens.revoke(account.id(), Purpose.RESET);
					}
				}));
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
