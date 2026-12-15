package dev.nightjar.user;

import java.net.URI;
import java.time.Instant;
import java.util.List;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Only a signed-in user manages tokens: requests made with a token are refused here. */
@RestController
@SecurityRequirement(name = "session")
@Tag(name = "API tokens", description = "Tokens with which scripts use the API without signing in")
@RequestMapping("/api/v1/auth/tokens")
class ApiTokenController {

	private final ApiTokens tokens;

	ApiTokenController(ApiTokens tokens) {
		this.tokens = tokens;
	}

	@GetMapping
	@Operation(summary = "List your API tokens", description = "Newest first. The tokens themselves are not shown.")
	List<TokenResponse> list(@AuthenticationPrincipal UserPrincipal user) {
		return tokens.list(user.id()).stream().map(TokenResponse::from).toList();
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	@Operation(summary = "Create an API token", description = """
			The response is the only place where the token appears: store it right away. \
			Send it as `Authorization: Bearer <token>`. At most 10 tokens per account.""")
	ResponseEntity<CreatedTokenResponse> create(@AuthenticationPrincipal UserPrincipal user,
			@Valid @RequestBody CreateTokenRequest request) {
		ApiTokens.CreatedToken created = tokens.create(user.id(), request.name().strip())
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
					"You already have the maximum of %d API tokens; revoke one to create another"
						.formatted(ApiTokens.MAX_PER_USER)));
		return ResponseEntity.created(URI.create("/api/v1/auth/tokens/" + created.details().id()))
			.body(CreatedTokenResponse.from(created));
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "Revoke an API token", description = "Requests with it are refused from now on.")
	void revoke(@AuthenticationPrincipal UserPrincipal user, @PathVariable long id) {
		if (!tokens.revoke(user.id(), id)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such API token");
		}
	}

	/** @param name what the token is for, such as the script that uses it */
	record CreateTokenRequest(@NotBlank @Size(max = 100) @Pattern(regexp = "\\P{Cntrl}*",
			message = "must not contain control characters") String name) {
	}

	/**
	 * @param hint the last characters of the token, to tell it apart
	 * @param lastUsedAt to the minute; null if it was never used
	 */
	record TokenResponse(long id, String name, String hint, Instant createdAt, Instant lastUsedAt) {

		static TokenResponse from(ApiTokens.ApiToken token) {
			return new TokenResponse(token.id(), token.name(), token.hint(), token.createdAt(), token.lastUsedAt());
		}

	}

	/** @param token shown only this once */
	record CreatedTokenResponse(long id, String name, String hint, Instant createdAt, Instant lastUsedAt,
			String token) {

		static CreatedTokenResponse from(ApiTokens.CreatedToken created) {
			ApiTokens.ApiToken details = created.details();
			return new CreatedTokenResponse(details.id(), details.name(), details.hint(), details.createdAt(),
					details.lastUsedAt(), created.token());
		}

	}

}
