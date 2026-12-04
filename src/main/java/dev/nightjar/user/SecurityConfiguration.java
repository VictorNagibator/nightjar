package dev.nightjar.user;

import java.time.Clock;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Session-based authentication for the API. Unsafe requests carry the value of the
 * {@code XSRF-TOKEN} cookie in the {@code X-XSRF-TOKEN} header.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ LoginProperties.class, RegistrationProperties.class })
class SecurityConfiguration {

	private static final String LOGIN_URL = "/api/v1/auth/login";

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver, LoginThrottle throttle,
			Clock clock) {
		var problems = new ProblemResponses(resolver);
		http.authorizeHttpRequests((requests) -> requests
			.requestMatchers(HttpMethod.POST, "/api/v1/auth/register").permitAll()
			.requestMatchers("/actuator/health/**", "/error").permitAll()
			.anyRequest().authenticated());
		// A form post, so that the web interface to come can share it with the API.
		http.formLogin((login) -> login.loginPage("/login")
			.loginProcessingUrl(LOGIN_URL)
			.usernameParameter(LoginThrottle.EMAIL_PARAMETER)
			.successHandler((request, response, authentication) -> {
				throttle.recordSuccess(request);
				// The token changes on login: issue the new cookie right away.
				CsrfCookieFilter.loadToken(request);
				response.setStatus(HttpStatus.NO_CONTENT.value());
			})
			.failureHandler((request, response, ex) -> {
				throttle.recordFailure(request);
				problems.send(request, response, HttpStatus.UNAUTHORIZED, "Invalid email or password");
			}));
		http.addFilterBefore(new LoginThrottleFilter(LOGIN_URL, throttle, problems, clock),
				UsernamePasswordAuthenticationFilter.class);
		http.logout((logout) -> logout.logoutUrl("/api/v1/auth/logout")
			.logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)));
		http.csrf((csrf) -> csrf.spa());
		http.addFilterAfter(new CsrfCookieFilter(), CsrfFilter.class);
		http.exceptionHandling((exceptions) -> exceptions
			.authenticationEntryPoint((request, response, ex) -> problems.send(request, response,
					HttpStatus.UNAUTHORIZED, "Authentication is required"))
			.accessDeniedHandler((request, response, ex) -> problems.send(request, response,
					HttpStatus.FORBIDDEN, ex.getMessage())));
		// An API client repeats the request itself; saving it would only create sessions.
		http.requestCache((cache) -> cache.requestCache(new NullRequestCache()));
		return http.build();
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
