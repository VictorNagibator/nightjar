package dev.nightjar.web;

import java.util.List;
import java.util.Map;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OpenApiCustomizer;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The description of the REST API, served at /v3/api-docs and shown by Swagger UI. */
@Configuration(proxyBeanMethods = false)
class ApiDocumentation {

	private static final String SESSION = "session";

	private static final String TOKEN = "token";

	private static final String PROBLEM = "Problem";

	private static final String ACCOUNT_TAG = "Account";

	@Bean
	OpenAPI nightjarApi(@Value("${nightjar.version}") String version) {
		return new OpenAPI()
			.info(new Info().title("Nightjar API")
				.version(version)
				.description("""
						Uptime monitoring for websites and APIs.

						Sign in with `POST /api/v1/auth/login`, which sets the `SESSION` cookie. \
						Every response without an `XSRF-TOKEN` cookie sets one; unsafe requests must \
						send its value in the `X-XSRF-TOKEN` header. Swagger UI does both for you. \
						Scripts can instead send an API token, made on the Account page or with \
						`POST /api/v1/auth/tokens`, as `Authorization: Bearer <token>`: no session, \
						no CSRF token. Errors are problem details (RFC 9457).""")
				.license(new License().name("MIT").url("https://opensource.org/license/mit")))
			.components(new Components()
				.addSecuritySchemes(SESSION,
						new SecurityScheme().type(SecurityScheme.Type.APIKEY)
							.in(SecurityScheme.In.COOKIE)
							.name("SESSION")
							.description("Set by signing in."))
				.addSecuritySchemes(TOKEN,
						new SecurityScheme().type(SecurityScheme.Type.HTTP)
							.scheme("bearer")
							.description("An API token, such as nj_…; it cannot manage API tokens."))
				.addSchemas(PROBLEM, problemSchema()))
			.addSecurityItem(new SecurityRequirement().addList(SESSION))
			.addSecurityItem(new SecurityRequirement().addList(TOKEN));
	}

	/**
	 * Adds what no controller declares: signing in and out, which Spring Security handles,
	 * and the errors that any operation may answer with.
	 */
	@Bean
	OpenApiCustomizer additions() {
		return (api) -> {
			api.getPaths().forEach((path, item) -> item.readOperationsMap().forEach((method, operation) -> {
				ApiResponses responses = operation.getResponses();
				boolean open = operation.getSecurity() != null && operation.getSecurity().isEmpty();
				if (!open) {
					responses.putIfAbsent("401", problem("Not signed in, or the API token is invalid"));
				}
				if (path.contains("{id}")) {
					responses.putIfAbsent("404", problem(path.startsWith("/api/v1/auth/tokens") ? "No such token, or not yours"
							: "No such monitor, or not yours"));
				}
				if (operation.getRequestBody() != null
						|| (operation.getParameters() != null && !operation.getParameters().isEmpty())) {
					responses.putIfAbsent("400", problem("Invalid input"));
				}
				if (method != PathItem.HttpMethod.GET) {
					responses.putIfAbsent("403", problem("Missing or wrong X-XSRF-TOKEN header, with a session"));
				}
			}));
			// Their responses are complete as they are.
			api.getPaths().addPathItem("/api/v1/auth/login", new PathItem().post(login()));
			api.getPaths().addPathItem("/api/v1/auth/logout", new PathItem().post(logout()));
		};
	}

	private static Operation login() {
		Schema<?> form = new ObjectSchema().addProperty("email", new StringSchema().format("email"))
			.addProperty("password", new StringSchema().format("password"))
			.addProperty("code", new StringSchema().description("From the authenticator app, or a recovery code; "
					+ "only for accounts with two-factor authentication"))
			.required(List.of("email", "password"));
		return new Operation().addTagsItem(ACCOUNT_TAG)
			.summary("Sign in")
			.description("""
					Sets the `SESSION` cookie and a new `XSRF-TOKEN`. After 5 failures for one email, \
					or 20 from one client network, sign-ins are refused for 15 minutes.""")
			.operationId("login")
			.security(List.of())
			.requestBody(new RequestBody().required(true)
				.content(new Content().addMediaType("application/x-www-form-urlencoded",
						new MediaType().schema(form))))
			.responses(new ApiResponses().addApiResponse("204", new ApiResponse().description("Signed in"))
				.addApiResponse("401", problem("Wrong email or password; or, with `codeRequired: true`, a missing or wrong `code`"))
				.addApiResponse("403", problem("Missing or wrong X-XSRF-TOKEN header, or the email is not confirmed"))
				.addApiResponse("429", problem("Too many failures; see Retry-After")));
	}

	private static Operation logout() {
		return new Operation().addTagsItem(ACCOUNT_TAG)
			.summary("Sign out")
			.operationId("logout")
			.security(List.of())
			.responses(new ApiResponses().addApiResponse("204", new ApiResponse().description("Signed out"))
				.addApiResponse("403", problem("Missing or wrong X-XSRF-TOKEN header")));
	}

	private static ApiResponse problem(String description) {
		return new ApiResponse().description(description)
			.content(new Content().addMediaType("application/problem+json",
					new MediaType().schema(new Schema<>().$ref("#/components/schemas/" + PROBLEM))));
	}

	private static Schema<?> problemSchema() {
		return new ObjectSchema().description("A problem detail, RFC 9457")
			.properties(Map.of("type", new StringSchema(), "title", new StringSchema(), "status",
					new IntegerSchema(), "detail", new StringSchema(), "instance", new StringSchema()));
	}

}
