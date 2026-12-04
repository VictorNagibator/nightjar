package dev.nightjar.user;

import java.io.IOException;
import java.time.Clock;

import dev.nightjar.web.Htmx;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Session-based authentication for the API. Unsafe requests carry the value of the
 * {@code XSRF-TOKEN} cookie in the {@code X-XSRF-TOKEN} header.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ LoginProperties.class, RegistrationProperties.class })
class SecurityConfiguration {

	private static final String LOGIN_URL = "/api/v1/auth/login";

	static final String LOGIN_PAGE = "/login";

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver, LoginThrottle throttle,
			Clock clock) {
		var problems = new ProblemResponses(resolver);
		http.authorizeHttpRequests((requests) -> requests
			.requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/register").permitAll()
			.requestMatchers(HttpMethod.GET, LOGIN_PAGE, "/register").permitAll()
			.requestMatchers("/actuator/health/**", "/error", "/css/**", "/js/**", "/webjars/**", "/favicon.svg")
			.permitAll()
			.anyRequest().authenticated());
		// A form post, shared by the API and the pages.
		http.formLogin((login) -> login.loginPage(LOGIN_PAGE)
			.loginProcessingUrl(LOGIN_URL)
			.usernameParameter(LoginThrottle.EMAIL_PARAMETER)
			.successHandler((request, response, authentication) -> {
				throttle.recordSuccess(request);
				// The token changes on login: issue the new cookie right away.
				CsrfCookieFilter.loadToken(request);
				if (Htmx.isRequest(request)) {
					Htmx.redirect(response, "/");
				}
				response.setStatus(HttpStatus.NO_CONTENT.value());
			})
			.failureHandler((request, response, ex) -> {
				throttle.recordFailure(request);
				problems.send(request, response, HttpStatus.UNAUTHORIZED, "Invalid email or password");
			}));
		http.addFilterBefore(new LoginThrottleFilter(LOGIN_URL, throttle, problems, clock),
				UsernamePasswordAuthenticationFilter.class);
		http.logout((logout) -> logout.logoutUrl("/api/v1/auth/logout")
			.logoutSuccessHandler((request, response, authentication) -> {
				if (Htmx.isRequest(request)) {
					Htmx.redirect(response, LOGIN_PAGE);
				}
				response.setStatus(HttpStatus.NO_CONTENT.value());
			}));
		http.csrf((csrf) -> csrf.spa());
		http.addFilterAfter(new CsrfCookieFilter(), CsrfFilter.class);
		http.exceptionHandling((exceptions) -> exceptions
			.defaultAuthenticationEntryPointFor((request, response, ex) -> problems.send(request, response,
					HttpStatus.UNAUTHORIZED, "Authentication is required"),
					PathPatternRequestMatcher.withDefaults().matcher("/api/**"))
			.defaultAuthenticationEntryPointFor(SecurityConfiguration::sendToLoginPage, AnyRequestMatcher.INSTANCE)
			.accessDeniedHandler((request, response, ex) -> problems.send(request, response,
					HttpStatus.FORBIDDEN, ex.getMessage())));
		// No inline scripts or styles anywhere, so that injected markup cannot run.
		http.headers((headers) -> headers.contentSecurityPolicy((csp) -> csp.policyDirectives(
				"default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
						+ "object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'")));
		// An API client repeats the request itself; saving it would only create sessions.
		http.requestCache((cache) -> cache.requestCache(new NullRequestCache()));
		return http.build();
	}

	/**
	 * A page needs a full reload to the login form. An htmx request would follow a plain
	 * redirect and put the form in place of a fragment.
	 */
	private static void sendToLoginPage(HttpServletRequest request, HttpServletResponse response,
			AuthenticationException ex) throws IOException {
		if (Htmx.isRequest(request)) {
			Htmx.redirect(response, LOGIN_PAGE);
			response.setStatus(HttpStatus.UNAUTHORIZED.value());
			return;
		}
		response.sendRedirect(LOGIN_PAGE);
	}

	/**
	 * BCrypt for new hashes. A stored value without a recognised prefix, such as
	 * {@code !}, never matches any password.
	 */
	@Bean
	PasswordEncoder passwordEncoder() {
		var encoder = (DelegatingPasswordEncoder) PasswordEncoderFactories.createDelegatingPasswordEncoder();
		encoder.setDefaultPasswordEncoderForMatches(new PasswordEncoder() {

			@Override
			public String encode(CharSequence rawPassword) {
				throw new UnsupportedOperationException();
			}

			@Override
			public boolean matches(CharSequence rawPassword, String encodedPassword) {
				return false;
			}

		});
		return encoder;
	}

}
