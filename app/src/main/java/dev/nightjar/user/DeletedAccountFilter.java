package dev.nightjar.user;

import java.io.IOException;
import java.util.function.Supplier;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.function.SingletonSupplier;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Treats a session whose account is gone as signed out. Deleting an account ends its
 * sessions, but a login under way at that moment stores its session only afterwards.
 * Requests that do not ask who the user is, as for a stylesheet, cost no query.
 */
final class DeletedAccountFilter extends OncePerRequestFilter {

	private final UserAccounts accounts;

	DeletedAccountFilter(UserAccounts accounts) {
		this.accounts = accounts;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		Supplier<SecurityContext> stored = SecurityContextHolder.getDeferredContext();
		SecurityContextHolder.setDeferredContext(SingletonSupplier.of(() -> withoutDeletedAccount(stored.get())));
		chain.doFilter(request, response);
	}

	private SecurityContext withoutDeletedAccount(SecurityContext context) {
		if (context.getAuthentication() != null && context.getAuthentication().getPrincipal() instanceof UserPrincipal user
				&& !accounts.exists(user.id())) {
			return SecurityContextHolder.createEmptyContext();
		}
		return context;
	}

}
