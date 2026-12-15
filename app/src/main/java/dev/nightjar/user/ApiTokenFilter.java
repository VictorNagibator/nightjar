package dev.nightjar.user;

import java.io.IOException;
import java.util.Optional;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates a request by the API token in its {@code Authorization: Bearer} header
 * (RFC 6750). A token that is not valid ends the request with 401, rather than letting
 * it go on without a user.
 */
final class ApiTokenFilter extends OncePerRequestFilter {

	private static final String SCHEME = "Bearer";

	private final SecurityContextHolderStrategy contexts = SecurityContextHolder.getContextHolderStrategy();

	private final ApiTokens tokens;

	private final ProblemResponses problems;

	ApiTokenFilter(ApiTokens tokens, ProblemResponses problems) {
		this.tokens = tokens;
		this.problems = problems;
	}

	/** Whether the request names a bearer token, valid or not. */
	static boolean hasBearerToken(HttpServletRequest request) {
		String header = request.getHeader(HttpHeaders.AUTHORIZATION);
		return header != null && header.regionMatches(true, 0, SCHEME, 0, SCHEME.length())
				&& (header.length() == SCHEME.length() || header.charAt(SCHEME.length()) == ' ');
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		Optional<UserPrincipal> user = hasBearerToken(request)
				? tokens.authenticate(request.getHeader(HttpHeaders.AUTHORIZATION).substring(SCHEME.length()).strip())
				: Optional.empty();
		if (user.isEmpty()) {
			problems.send(request, response, invalidToken());
			return;
		}
		SecurityContext context = contexts.createEmptyContext();
		context.setAuthentication(
				UsernamePasswordAuthenticationToken.authenticated(user.get(), null, user.get().getAuthorities()));
		contexts.setContext(context);
		chain.doFilter(request, response);
	}

	static ErrorResponseException invalidToken() {
		var ex = new ErrorResponseException(HttpStatus.UNAUTHORIZED);
		ex.setDetail("The API token is invalid or revoked");
		ex.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"");
		return ex;
	}

}
