package dev.nightjar.user;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import dev.nightjar.TestcontainersConfiguration;
import dev.nightjar.monitor.Monitors;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Commits for real: sessions are stored in transactions of their own, which would wait
 * for a transaction of the test forever.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AccountDeletionTests {

	private static final String EMAIL = "leaver@deletion.example.com";

	private static final String OTHER = "stayer@deletion.example.com";

	private static final String PASSWORD = "correct horse battery";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	UserAccounts accounts;

	@Autowired
	Monitors monitors;

	@Autowired
	TransactionTemplate transactions;

	private Cookie xsrf;

	@BeforeEach
	void fetchCsrfCookie() throws Exception {
		xsrf = mvc.perform(get("/livez")).andReturn().getResponse().getCookie("XSRF-TOKEN");
	}

	@BeforeEach
	@AfterEach
	void cleanUp() {
		jdbc.sql("DELETE FROM users WHERE email LIKE '%@deletion.example.com'").update();
		jdbc.sql("DELETE FROM spring_session WHERE principal_name LIKE '%@deletion.example.com'").update();
		jdbc.sql("DELETE FROM registration_attempts").update();
		jdbc.sql("DELETE FROM login_failures").update();
	}

	@Test
	void deletesTheAccountAndAllItsData() throws Exception {
		register(EMAIL, PASSWORD);
		register(OTHER, PASSWORD);
		Cookie elsewhere = lastCookie(login(EMAIL, PASSWORD).andReturn(), "SESSION");
		MvcResult login = login(EMAIL, PASSWORD).andReturn();
		Cookie session = lastCookie(login, "SESSION");
		Cookie token = lastCookie(login, "XSRF-TOKEN");
		mvc.perform(post("/api/v1/monitors").cookie(session, token)
			.header("X-XSRF-TOKEN", token.getValue())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\": \"Shop\", \"url\": \"https://example.com\"}")).andExpect(status().isCreated());

		deleteAccount(session, token, "wrong password").andExpect(status().isForbidden())
			.andExpect(jsonPath("$.detail").value("The password is wrong"));
		mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(status().isOk());

		deleteAccount(session, token, PASSWORD).andExpect(status().isNoContent());

		mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/v1/auth/me").cookie(elsewhere)).andExpect(status().isUnauthorized());
		login(EMAIL, PASSWORD).andExpect(status().isUnauthorized());
		login(OTHER, PASSWORD).andExpect(status().isNoContent());
		assertThat(jdbc.sql("SELECT count(*) FROM monitors WHERE name = 'Shop'").query(Long.class).single()).isZero();
	}

	@Test
	void changesThePasswordAndSignsOutEverywhere() throws Exception {
		register(EMAIL, PASSWORD);
		Cookie elsewhere = lastCookie(login(EMAIL, PASSWORD).andReturn(), "SESSION");
		MvcResult login = login(EMAIL, PASSWORD).andReturn();
		Cookie session = lastCookie(login, "SESSION");
		Cookie token = lastCookie(login, "XSRF-TOKEN");
		String changed = "another long passphrase";

		changePassword(session, token, "wrong password", changed).andExpect(status().isForbidden());
		changePassword(session, token, PASSWORD, "short").andExpect(status().isBadRequest());
		mvc.perform(post("/account/password").cookie(session, token)
			.header("X-XSRF-TOKEN", token.getValue())
			.param("currentPassword", PASSWORD)
			.param("newPassword", "short"))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(containsString("New password:")));
		mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(status().isOk());

		changePassword(session, token, PASSWORD, changed).andExpect(status().isNoContent());

		mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/v1/auth/me").cookie(elsewhere)).andExpect(status().isUnauthorized());
		login(EMAIL, PASSWORD).andExpect(status().isUnauthorized());

		MvcResult again = login(EMAIL, changed).andExpect(status().isNoContent()).andReturn();
		Cookie newToken = lastCookie(again, "XSRF-TOKEN");
		mvc.perform(post("/account/password").cookie(lastCookie(again, "SESSION"), newToken)
			.header("X-XSRF-TOKEN", newToken.getValue())
			.header("HX-Request", "true")
			.param("currentPassword", changed)
			.param("newPassword", PASSWORD))
			.andExpect(status().isOk())
			.andExpect(header().string("HX-Redirect", "/login?reset"));
		login(EMAIL, PASSWORD).andExpect(status().isNoContent());
	}

	/** A stolen session must not make up for the limit on logins. */
	@Test
	void limitsGuessesAtThePasswordOfASession() throws Exception {
		register(EMAIL, PASSWORD);
		MvcResult login = login(EMAIL, PASSWORD).andReturn();
		Cookie session = lastCookie(login, "SESSION");
		Cookie token = lastCookie(login, "XSRF-TOKEN");
		for (int i = 0; i < 5; i++) {
			deleteAccount(session, token, "wrong password").andExpect(status().isForbidden());
		}

		deleteAccount(session, token, PASSWORD).andExpect(status().isTooManyRequests())
			.andExpect(header().string("Retry-After", matchesPattern("\\d+")));
	}

	@Test
	void deletesTheAccountOnItsPage() throws Exception {
		register(EMAIL, PASSWORD);
		MvcResult login = login(EMAIL, PASSWORD).andReturn();
		Cookie session = lastCookie(login, "SESSION");
		Cookie token = lastCookie(login, "XSRF-TOKEN");

		mvc.perform(post("/account/delete").cookie(session, token)
			.header("X-XSRF-TOKEN", token.getValue())
			.param("password", "wrong password"))
			.andExpect(status().isForbidden())
			.andExpect(content().string(containsString("The password is wrong")));
		mvc.perform(post("/account/delete").cookie(session, token)
			.header("X-XSRF-TOKEN", token.getValue())
			.param("password", PASSWORD))
			.andExpect(status().isOk())
			.andExpect(header().string("HX-Redirect", "/login?deleted"));
		mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(status().isUnauthorized());
	}

	/** A check locks its monitor, then the owner through the foreign key of an alert. */
	@Test
	void waitsForACheckThatIsBeingRecorded() throws Exception {
		register(EMAIL, PASSWORD);
		long user = accounts.findByEmail(EMAIL).orElseThrow().id();
		long monitor = jdbc
			.sql("INSERT INTO monitors (user_id, name, url) VALUES (?, 'Shop', 'https://example.com') RETURNING id")
			.param(user)
			.query(Long.class)
			.single();

		CompletableFuture<Void> deletion = transactions.execute((_) -> {
			monitors.lock(monitor);
			var started = CompletableFuture.runAsync(() -> accounts.delete(user));
			awaitBlockedTransaction();
			jdbc.sql("SELECT id FROM users WHERE id = ? FOR KEY SHARE").param(user).query(Long.class).single();
			return started;
		});

		deletion.get(10, TimeUnit.SECONDS);
		assertThat(accounts.findByEmail(EMAIL)).isEmpty();
	}

	/** As when a login under way stores its session just after the deletion. */
	@Test
	void refusesASessionThatOutlivedItsAccount() throws Exception {
		register(EMAIL, PASSWORD);
		Cookie session = lastCookie(login(EMAIL, PASSWORD).andReturn(), "SESSION");
		jdbc.sql("DELETE FROM users WHERE email = ?").param(EMAIL).update();

		mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(status().isUnauthorized());
		mvc.perform(get("/account").cookie(session)).andExpect(redirectedUrl("/login"));
	}

	private ResultActions changePassword(Cookie session, Cookie token, String current, String changed) throws Exception {
		return mvc.perform(post("/api/v1/auth/me/password").cookie(session, token)
			.header("X-XSRF-TOKEN", token.getValue())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"currentPassword\": \"%s\", \"newPassword\": \"%s\"}".formatted(current, changed)));
	}

	private void awaitBlockedTransaction() {
		Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
		while (!jdbc.sql("SELECT EXISTS (SELECT 1 FROM pg_locks WHERE NOT granted)").query(Boolean.class).single()) {
			assertThat(Instant.now()).as("the deletion waits for the check").isBefore(deadline);
			Thread.onSpinWait();
		}
	}

	private ResultActions deleteAccount(Cookie session, Cookie token, String password) throws Exception {
		return mvc.perform(post("/api/v1/auth/me/deletion").cookie(session, token)
			.header("X-XSRF-TOKEN", token.getValue())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"password\": \"" + password + "\"}"));
	}

	private ResultActions register(String email, String password) throws Exception {
		return register(email, password, "127.0.0.1");
	}

	private ResultActions register(String email, String password, String clientAddress) throws Exception {
		return mvc.perform(post("/api/v1/auth/register").with((request) -> {
			request.setRemoteAddr(clientAddress);
			return request;
		}).cookie(xsrf)
			.header("X-XSRF-TOKEN", xsrf.getValue())
			.contentType(MediaType.APPLICATION_JSON)
			.content(body(email, password)));
	}

	private ResultActions login(String email, String password) throws Exception {
		return login(email, password, "127.0.0.1");
	}

	private ResultActions login(String email, String password, String clientAddress) throws Exception {
		return mvc.perform(post("/api/v1/auth/login").with((request) -> {
			request.setRemoteAddr(clientAddress);
			return request;
		}).cookie(xsrf).header("X-XSRF-TOKEN", xsrf.getValue()).param("email", email).param("password", password));
	}

	/** A cookie may be cleared and then set again: the last one wins, as in a browser. */
	private static Cookie lastCookie(MvcResult result, String name) {
		return Arrays.stream(result.getResponse().getCookies())
			.filter((cookie) -> cookie.getName().equals(name))
			.reduce((first, second) -> second)
			.orElseThrow();
	}

	private static String body(String email, String password) {
		return """
				{"email": "%s", "password": "%s"}""".formatted(email, password);
	}

}
