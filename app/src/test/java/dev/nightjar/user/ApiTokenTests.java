package dev.nightjar.user;

import dev.nightjar.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import static dev.nightjar.Xsrf.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class ApiTokenTests {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ApiTokens tokens;

	@Autowired
	UserAccounts accounts;

	private long userId;

	@BeforeEach
	void createUser() {
		userId = jdbc.sql("""
				INSERT INTO users (email, password_hash) VALUES ('user@example.com', '!')
				ON CONFLICT (lower(email)) DO UPDATE SET email = EXCLUDED.email
				RETURNING id
				""").query(Long.class).single();
	}

	@Test
	@WithUser
	void createsTokenThatIsShownOnce() throws Exception {
		mvc.perform(post("/api/v1/auth/tokens").with(xsrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\": \" Deploy script \"}"))
			.andExpect(status().isCreated())
			.andExpect(header().string(HttpHeaders.LOCATION, startsWith("/api/v1/auth/tokens/")))
			.andExpect(jsonPath("$.name").value("Deploy script"))
			.andExpect(jsonPath("$.token").value(startsWith("nj_")))
			.andExpect(jsonPath("$.lastUsedAt").doesNotExist());

		mvc.perform(get("/api/v1/auth/tokens"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$", hasSize(1)))
			.andExpect(jsonPath("$[0].name").value("Deploy script"))
			.andExpect(jsonPath("$[0].hint").exists())
			.andExpect(jsonPath("$[0].token").doesNotExist());
		assertThat(jdbc.sql("SELECT count(*) FROM api_tokens WHERE user_id = ? AND hint ~ '^[A-Za-z0-9_-]{4}$'")
			.param(userId)
			.query(Long.class)
			.single()).isOne();
	}

	@Test
	@WithUser
	void validatesName() throws Exception {
		for (String name : new String[] { "\"\"", "\"   \"", "\"" + "x".repeat(101) + "\"", "\"a\\nb\"", "null" }) {
			mvc.perform(post("/api/v1/auth/tokens").with(xsrf())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\": " + name + "}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errors[0].field").value("name"));
		}
	}

	@Test
	@WithUser
	void limitsTokensPerUser() throws Exception {
		for (int i = 0; i < ApiTokens.MAX_PER_USER; i++) {
			assertThat(tokens.create(userId, "token " + i)).isPresent();
		}

		mvc.perform(post("/api/v1/auth/tokens").with(xsrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\": \"one too many\"}"))
			.andExpect(status().isConflict())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
	}

	@Test
	void actsAsItsUserWithoutSessionOrCsrfToken() throws Exception {
		String token = tokens.create(userId, "script").orElseThrow().token();

		mvc.perform(bearer(get("/api/v1/auth/me"), token))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.email").value("user@example.com"))
			.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
		mvc.perform(bearer(post("/api/v1/monitors"), token).contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\": \"Blog\", \"url\": \"https://example.com\"}"))
			.andExpect(status().isCreated());

		assertThat(jdbc.sql("SELECT count(*) FROM monitors WHERE user_id = ?").param(userId).query(Long.class).single())
			.isOne();
		assertThat(jdbc.sql("SELECT last_used_at FROM api_tokens WHERE user_id = ?")
			.param(userId)
			.query(java.time.OffsetDateTime.class)
			.single()).isNotNull();
	}

	@Test
	void acceptsSchemeInAnyCase() throws Exception {
		String token = tokens.create(userId, "script").orElseThrow().token();

		mvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "bearer " + token))
			.andExpect(status().isOk());
	}

	@Test
	void refusesUnknownTokens() throws Exception {
		String valid = tokens.create(userId, "script").orElseThrow().token();

		for (String token : new String[] { "nj_" + "A".repeat(43), valid.substring(3), valid + "x", "", "nj_",
				"x".repeat(1000) }) {
			mvc.perform(bearer(get("/api/v1/monitors"), token))
				.andExpect(status().isUnauthorized())
				.andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\""))
				.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.detail").value("The API token is invalid or revoked"));
		}
	}

	/** Otherwise a stolen token could make itself a successor that outlives its revocation. */
	@Test
	void cannotManageTokens() throws Exception {
		String token = tokens.create(userId, "script").orElseThrow().token();
		long id = tokens.list(userId).getFirst().id();

		mvc.perform(bearer(get("/api/v1/auth/tokens"), token)).andExpect(status().isForbidden());
		mvc.perform(bearer(post("/api/v1/auth/tokens"), token).contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\": \"successor\"}")).andExpect(status().isForbidden());
		mvc.perform(bearer(delete("/api/v1/auth/tokens/" + id), token)).andExpect(status().isForbidden());

		assertThat(tokens.list(userId)).hasSize(1);
	}

	@Test
	@WithUser
	void revokedTokenStopsWorking() throws Exception {
		String token = tokens.create(userId, "script").orElseThrow().token();
		long id = tokens.list(userId).getFirst().id();

		mvc.perform(delete("/api/v1/auth/tokens/" + id).with(xsrf())).andExpect(status().isNoContent());
		mvc.perform(delete("/api/v1/auth/tokens/" + id).with(xsrf())).andExpect(status().isNotFound());

		mvc.perform(bearer(get("/api/v1/monitors"), token)).andExpect(status().isUnauthorized());
	}

	@Test
	@WithUser
	void cannotRevokeAnotherUsersToken() throws Exception {
		long bob = jdbc.sql("INSERT INTO users (email, password_hash) VALUES ('bob@example.com', '!') RETURNING id")
			.query(Long.class)
			.single();
		String token = tokens.create(bob, "bob's").orElseThrow().token();
		long id = tokens.list(bob).getFirst().id();

		mvc.perform(delete("/api/v1/auth/tokens/" + id).with(xsrf())).andExpect(status().isNotFound());
		mvc.perform(get("/api/v1/auth/tokens")).andExpect(jsonPath("$", hasSize(0)));

		mvc.perform(bearer(get("/api/v1/auth/me"), token)).andExpect(jsonPath("$.email").value("bob@example.com"));
	}

	@Test
	void passwordChangeRevokesTokens() throws Exception {
		String token = tokens.create(userId, "script").orElseThrow().token();

		accounts.changePassword(userId, "a new password");

		mvc.perform(bearer(get("/api/v1/monitors"), token)).andExpect(status().isUnauthorized());
	}

	/** Pages need a session: a browser never sends the header by itself. */
	@Test
	void doesNotOpenPages() throws Exception {
		String token = tokens.create(userId, "script").orElseThrow().token();

		mvc.perform(bearer(get("/"), token)).andExpect(status().isFound()).andExpect(redirectedUrl("/login"));
	}

	@Test
	@WithUser
	void managesTokensOnTheAccountPage() throws Exception {
		mvc.perform(get("/account"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("API tokens")))
			.andExpect(content().string(containsString("0 of 10")));

		mvc.perform(post("/account/tokens").with(xsrf()).header("HX-Request", "true").param("name", "CI"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("it is not shown again")))
			.andExpect(content().string(containsString("value=\"nj_")))
			.andExpect(content().string(containsString("1 of 10")));
		long id = tokens.list(userId).getFirst().id();

		mvc.perform(get("/account")).andExpect(content().string(not(containsString("value=\"nj_"))));

		mvc.perform(post("/account/tokens").with(xsrf()).header("HX-Request", "true").param("name", " "))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(containsString("Name the token")));

		mvc.perform(delete("/account/tokens/" + id).with(xsrf()).header("HX-Request", "true"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("0 of 10")));
		assertThat(tokens.list(userId)).isEmpty();
	}

	private static MockHttpServletRequestBuilder bearer(MockHttpServletRequestBuilder request, String token) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
	}

}
