package dev.nightjar.statuspage;

import dev.nightjar.web.ContentSecurityPolicy;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;

/**
 * Public pages are read-only and the same for everyone, so that shared caches may keep
 * them. They ignore the session: the signed-in user is not even known there, and no
 * cookie is set, neither a session nor a CSRF one.
 */
@Configuration(proxyBeanMethods = false)
class PublicPageSecurity {

	static final String PATH_PREFIX = "/status/";

	@Bean
	@Order(Ordered.HIGHEST_PRECEDENCE)
	SecurityFilterChain publicPageSecurityFilterChain(HttpSecurity http) {
		http.securityMatcher(PATH_PREFIX + "**")
			.authorizeHttpRequests((requests) -> requests.requestMatchers(HttpMethod.GET, PATH_PREFIX + "*")
				.permitAll()
				// Asked by uptime checkers and proxies; answered like GET, without the body.
				.requestMatchers(HttpMethod.HEAD, PATH_PREFIX + "*")
				.permitAll()
				.anyRequest()
				.denyAll())
			.securityContext((context) -> context.securityContextRepository(new RequestAttributeSecurityContextRepository()))
			.sessionManagement((sessions) -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.requestCache((cache) -> cache.disable())
			// Nothing here changes state, and nothing but GET and HEAD is let through.
			.csrf((csrf) -> csrf.disable())
			.headers((headers) -> headers
				.contentSecurityPolicy((csp) -> csp.policyDirectives(ContentSecurityPolicy.DIRECTIVES))
				// The page sets its own Cache-Control.
				.cacheControl((cacheControl) -> cacheControl.disable()));
		return http.build();
	}

}
