package dev.nightjar.user;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.support.WithSecurityContext;
import org.springframework.security.test.context.support.WithSecurityContextFactory;

/**
 * Runs a test as a user that exists in the database, creating it if necessary. In a
 * transactional test the user is created inside the test's transaction.
 */
@Target({ ElementType.TYPE, ElementType.METHOD })
@Retention(RetentionPolicy.RUNTIME)
@WithSecurityContext(factory = WithUser.Factory.class)
public @interface WithUser {

	String value() default "user@example.com";

	final class Factory implements WithSecurityContextFactory<WithUser> {

		private final JdbcClient jdbc;

		Factory(JdbcClient jdbc) {
			this.jdbc = jdbc;
		}

		@Override
		public SecurityContext createSecurityContext(WithUser annotation) {
			long id = jdbc.sql("""
					INSERT INTO users (email, password_hash) VALUES (:email, '!')
					ON CONFLICT (lower(email)) DO UPDATE SET email = EXCLUDED.email
					RETURNING id
					""").param("email", annotation.value()).query(Long.class).single();
			var user = new UserPrincipal(id, annotation.value(), null);
			SecurityContext context = SecurityContextHolder.createEmptyContext();
			context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities()));
			return context;
		}

	}

}
