package dev.nightjar.user;

import java.io.Serial;
import java.util.Collection;
import java.util.List;

import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

/**
 * The authenticated user as kept in the session. The password hash is erased once
 * authentication succeeds, so it is never stored with the session.
 */
final class UserPrincipal implements UserDetails, CredentialsContainer {

	@Serial
	private static final long serialVersionUID = 1L;

	private final long id;

	private final String email;

	private String passwordHash;

	/** False while the email awaits confirmation, if this server sends email. */
	private final boolean enabled;

	UserPrincipal(long id, String email, String passwordHash) {
		this(id, email, passwordHash, true);
	}

	UserPrincipal(long id, String email, String passwordHash, boolean enabled) {
		this.id = id;
		this.email = email;
		this.passwordHash = passwordHash;
		this.enabled = enabled;
	}

	long id() {
		return id;
	}

	@Override
	public String getUsername() {
		return email;
	}

	@Override
	public String getPassword() {
		return passwordHash;
	}

	@Override
	public Collection<? extends GrantedAuthority> getAuthorities() {
		return List.of();
	}

	@Override
	public boolean isEnabled() {
		return enabled;
	}

	@Override
	public void eraseCredentials() {
		passwordHash = null;
	}

}
