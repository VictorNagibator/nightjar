package dev.nightjar.user;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
class SecurityCurrentUser implements CurrentUser {

	@Override
	public long id() {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication != null && authentication.getPrincipal() instanceof UserPrincipal user) {
			return user.id();
		}
		throw new IllegalStateException("No authenticated user");
	}

}
