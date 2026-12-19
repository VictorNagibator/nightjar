package dev.nightjar.user;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.authentication.WebAuthenticationDetails;

/**
 * Checks the password, and then the code of users with a second factor. Both come in one
 * request, so that nobody is ever half signed in.
 */
final class TwoFactorAuthenticationProvider extends DaoAuthenticationProvider {

	private final TwoFactor twoFactor;

	private final LoginThrottle throttle;

	TwoFactorAuthenticationProvider(UserAccounts accounts, TwoFactor twoFactor, LoginThrottle throttle) {
		super(accounts);
		this.twoFactor = twoFactor;
		this.throttle = throttle;
	}

	@Override
	protected void additionalAuthenticationChecks(UserDetails user, UsernamePasswordAuthenticationToken authentication) {
		super.additionalAuthenticationChecks(user, authentication);
		String code = null;
		if (authentication.getDetails() instanceof LoginDetails details) {
			code = details.code;
			// The details go on to the session, where the code has no business.
			authentication.setDetails(new WebAuthenticationDetails(details.getRemoteAddress(), details.getSessionId()));
		}
		long userId = ((UserPrincipal) user).id();
		if (!twoFactor.enabled(userId)) {
			return;
		}
		if (code == null || code.isBlank()) {
			throw TwoFactorException.missing();
		}
		throttle.acquireCode(userId).ifPresent((blockedUntil) -> {
			throw new TooManyCodesException(blockedUntil);
		});
		if (!twoFactor.accept(userId, code)) {
			throw TwoFactorException.wrong();
		}
		throttle.forgetCodes(userId);
	}

	/** What the login form posted besides the email and password. */
	static final class LoginDetails extends WebAuthenticationDetails {

		static final String CODE_PARAMETER = "code";

		private final transient String code;

		LoginDetails(HttpServletRequest request) {
			super(request);
			this.code = request.getParameter(CODE_PARAMETER);
		}

	}

}
