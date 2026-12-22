package dev.nightjar.user;

import java.io.IOException;

import dev.nightjar.web.ContentSecurityPolicy;
import dev.nightjar.web.Htmx;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.actuate.autoconfigure.web.server.ManagementPortType;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Session-based authentication for the pages and the API. Unsafe requests carry the
 * value of the {@code XSRF-TOKEN} cookie in the {@code X-XSRF-TOKEN} header. API
 * clients may send an API token instead.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ LoginProperties.class, RegistrationProperties.class, MailProperties.class })
class SecurityConfiguration {

	private static final String LOGIN_URL = "/api/v1/auth/login";

	static final String LOGIN_PAGE = "/login";

	/**
	 * Actuator answers without authentication on its own port, which only the network
	 * inside can reach and where Prometheus scrapes it. While that port differs from the
	 * main one, the matcher matches requests to it alone. Should actuator share the main
	 * port, its endpoints are closed rather than public.
	 */
	@Bean
	@Order(Ordered.HIGHEST_PRECEDENCE + 1)
	SecurityFilterChain managementSecurityFilterChain(HttpSecurity http, Environment environment) {
		boolean ownPort = ManagementPortType.get(environment) == ManagementPortType.DIFFERENT;
		http.securityMatcher(EndpointRequest.toAnyEndpoint())
			.authorizeHttpRequests((requests) -> {
				if (ownPort) {
					requests.requestMatchers(HttpMethod.GET, "/actuator/**").permitAll();
				}
				requests.anyRequest().denyAll();
			})
			.securityContext((context) -> context.securityContextRepository(new RequestAttributeSecurityContextRepository()))
			.sessionManagement((sessions) -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.requestCache((cache) -> cache.disable())
			// No session or cookie is used here, and nothing but GET is let through.
			.csrf((csrf) -> csrf.disable());
		return http.build();
	}

	/**
	 * API requests with a bearer token: no session, so no CSRF token either, since the
	 * browser never adds the header by itself. A session cookie sent along is ignored.
	 * Tokens cannot change the password, delete the account, nor manage tokens: a stolen one cannot make itself a successor.
	 */
	@Bean
	@Order(Ordered.HIGHEST_PRECEDENCE + 2)
	SecurityFilterChain apiTokenSecurityFilterChain(HttpSecurity http,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver, ApiTokens tokens) {
		var problems = new ProblemResponses(resolver);
		RequestMatcher api = PathPatternRequestMatcher.withDefaults().matcher("/api/**");
		http.securityMatcher((request) -> ApiTokenFilter.hasBearerToken(request) && api.matches(request))
			.authorizeHttpRequests((requests) -> requests
				.requestMatchers("/api/v1/auth/tokens", "/api/v1/auth/tokens/**", "/api/v1/auth/me/password",
						"/api/v1/auth/me/deletion")
				.denyAll()
				.anyRequest()
				.authenticated())
			.addFilterBefore(new ApiTokenFilter(tokens, problems), BasicAuthenticationFilter.class)
			.securityContext((context) -> context.securityContextRepository(new RequestAttributeSecurityContextRepository()))
			.sessionManagement((sessions) -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.requestCache((cache) -> cache.disable())
			.csrf((csrf) -> csrf.disable())
			.exceptionHandling((exceptions) -> exceptions
				.authenticationEntryPoint((request, response, ex) -> problems.send(request, response,
						ApiTokenFilter.invalidToken()))
				.accessDeniedHandler((request, response, ex) -> problems.send(request, response, HttpStatus.FORBIDDEN,
						"API tokens cannot do this: sign in instead")))
			.headers((headers) -> headers
				.contentSecurityPolicy((csp) -> csp.policyDirectives(ContentSecurityPolicy.DIRECTIVES)));
		return http.build();
	}

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver, LoginThrottle throttle,
			UserAccounts accounts) {
		var problems = new ProblemResponses(resolver);
		http.authorizeHttpRequests((requests) -> requests
			.requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/register").permitAll()
			.requestMatchers(HttpMethod.GET, LOGIN_PAGE, "/register").permitAll()
			// Reached from emails, by people who cannot sign in.
			.requestMatchers("/verify-email", "/verify-email/resend", "/password-reset", "/password-reset/confirm")
			.permitAll()
			.requestMatchers("/livez", "/readyz", "/error", "/css/**", "/js/**", "/webjars/**", "/favicon.svg")
			.permitAll()
			// The API description; the code is public anyway.
			.requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**")
			.permitAll()
			.anyRequest().authenticated());
		// A form post, shared by the API and the pages.
		http.formLogin((login) -> login.loginPage(LOGIN_PAGE)
			.loginProcessingUrl(LOGIN_URL)
			.usernameParameter(LoginThrottle.EMAIL_PARAMETER)
			.authenticationDetailsSource(TwoFactorAuthenticationProvider.LoginDetails::new)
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
				if (ex instanceof DisabledException) {
					// The password was right: nothing to guess here.
					throttle.release(request);
					problems.send(request, response, HttpStatus.FORBIDDEN,
							"Confirm your email address first: follow the link we sent you");
					return;
				}
				if (ex instanceof TwoFactorException codeNeeded) {
					if (codeNeeded.isMissing()) {
						throttle.release(request);
					}
					// A wrong code stays counted: six digits would not stand guessing for long.
					problems.askForCode(request, response, codeNeeded.getMessage());
					return;
				}
				if (ex instanceof TooManyCodesException tooMany) {
					problems.send(request, response, throttle.refusal(tooMany.blockedUntil()));
					return;
				}
				// Already counted as a failure before the password was checked.
				problems.send(request, response, HttpStatus.UNAUTHORIZED, "Invalid email or password");
			}));
		http.addFilterBefore(new LoginThrottleFilter(LOGIN_URL, throttle, problems),
				UsernamePasswordAuthenticationFilter.class);
		http.logout((logout) -> logout.logoutUrl("/api/v1/auth/logout")
			.logoutSuccessHandler((request, response, authentication) -> {
				if (Htmx.isRequest(request)) {
					Htmx.redirect(response, LOGIN_PAGE);
				}
				response.setStatus(HttpStatus.NO_CONTENT.value());
			}));
		http.addFilterAfter(new DeletedAccountFilter(accounts), SecurityContextHolderFilter.class);
		http.csrf((csrf) -> csrf.spa());
		http.addFilterAfter(new CsrfCookieFilter(), CsrfFilter.class);
		http.exceptionHandling((exceptions) -> exceptions
			.defaultAuthenticationEntryPointFor((request, response, ex) -> problems.send(request, response,
					HttpStatus.UNAUTHORIZED, "Authentication is required"),
					PathPatternRequestMatcher.withDefaults().matcher("/api/**"))
			.defaultAuthenticationEntryPointFor(SecurityConfiguration::sendToLoginPage, AnyRequestMatcher.INSTANCE)
			.accessDeniedHandler((request, response, ex) -> problems.send(request, response,
					HttpStatus.FORBIDDEN, ex.getMessage())));
		http.headers((headers) -> headers
			.contentSecurityPolicy((csp) -> csp.policyDirectives(ContentSecurityPolicy.DIRECTIVES)));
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
	 * Tells an unconfirmed account apart only after its password matched, so that the
	 * answer reveals nothing to someone who does not know the password.
	 */
	@Bean
	AuthenticationProvider authenticationProvider(UserAccounts accounts, PasswordEncoder passwordEncoder,
			TwoFactor twoFactor, LoginThrottle throttle) {
		var provider = new TwoFactorAuthenticationProvider(accounts, twoFactor, throttle);
		provider.setPasswordEncoder(passwordEncoder);
		provider.setPreAuthenticationChecks((user) -> {
		});
		provider.setPostAuthenticationChecks((user) -> {
			if (!user.isEnabled()) {
				throw new DisabledException("The email address is not confirmed");
			}
		});
		return provider;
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
