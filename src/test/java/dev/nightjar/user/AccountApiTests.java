package dev.nightjar.user;

import java.util.Arrays;

import dev.nightjar.TestcontainersConfiguration;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Goes through the filters as a browser would: real cookies, no test shortcuts. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class AccountApiTests {

	private static final String EMAIL = "Alice@Example.com";

	private static final String PASSWORD = "correct horse battery";

	@Autowired
	MockMvc mvc;

	private Cookie xsrf;

	@BeforeEach
	void fetchCsrfCookie() throws Exception {
		xsrf = mvc.perform(get("/actuator/health")).andReturn().getResponse().getCookie("XSRF-TOKEN");
		assertThat(xsrf).isNotNull();
	}

	@Test
	void registersLogsInAndOut() throws Exception {
		register(EMAIL, PASSWORD).andExpect(status().isCreated()).andExpect(jsonPath("$.email").value(EMAIL));

		MvcResult login = login("alice@example.com", PASSWORD).andExpect(status().isNoContent()).andReturn();
		var session = (MockHttpSession) login.getRequest().getSession(false);
		Cookie rotated = lastXsrfCookie(login);
		assertThat(rotated.getValue()).isNotEqualTo(xsrf.getValue());

		mvc.perform(get("/api/v1/auth/me").session(session))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.email").value(EMAIL));
		mvc.perform(get("/api/v1/monitors").session(session)).andExpect(status().isOk());

		mvc.perform(post("/api/v1/auth/logout").session(session).cookie(rotated)
			.header("X-XSRF-TOKEN", rotated.getValue())).andExpect(status().isNoContent());
		mvc.perform(get("/api/v1/auth/me").session(session)).andExpect(status().isUnauthorized());
	}

	@Test
	void changesSessionIdOnLogin() throws Exception {
		register(EMAIL, PASSWORD);
		var session = new MockHttpSession();
		String before = session.getId();

		mvc.perform(post("/api/v1/auth/login").session(session).with((request) -> {
			// As if the browser sent the session cookie, perhaps planted by an attacker.
			request.setRequestedSessionId(before);
			request.setRequestedSessionIdValid(true);
			return request;
		}).cookie(xsrf).header("X-XSRF-TOKEN", xsrf.getValue()).param("email", EMAIL).param("password", PASSWORD))
			.andExpect(status().isNoContent());

		assertThat(session.getId()).isNotEqualTo(before);
	}

	@Test
	void refusesDuplicateEmailInAnyCase() throws Exception {
		register(EMAIL, PASSWORD).andExpect(status().isCreated());

		register(" ALICE@example.COM ", PASSWORD).andExpect(status().isConflict())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
	}

	@Test
	void validatesRegistration() throws Exception {
		register("not an email", "short").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[*].field").value(containsInAnyOrder("email", "password")));
		// 42 characters, but 84 bytes: BCrypt reads at most 72.
		register(EMAIL, "пароль".repeat(7)).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("password"));
	}

	@Test
	void rejectsWrongPasswordAndUnknownEmailAlike() throws Exception {
		register(EMAIL, PASSWORD);

		for (String[] attempt : new String[][] { { EMAIL, "wrong password" }, { "bob@example.com", PASSWORD },
				{ EMAIL, "x".repeat(100) } }) {
			login(attempt[0], attempt[1]).andExpect(status().isUnauthorized())
				.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.detail").value("Invalid email or password"));
		}
	}

	@Test
	void requiresAuthentication() throws Exception {
		mvc.perform(get("/api/v1/monitors"))
			.andExpect(status().isUnauthorized())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
	}

	@Test
	void requiresCsrfToken() throws Exception {
		mvc.perform(post("/api/v1/auth/register").cookie(xsrf)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body(EMAIL, PASSWORD)))
			.andExpect(status().isForbidden())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
		mvc.perform(post("/api/v1/auth/login").cookie(xsrf)
			.header("X-XSRF-TOKEN", "forged")
			.param("email", EMAIL)
			.param("password", PASSWORD)).andExpect(status().isForbidden());
	}

	private ResultActions register(String email, String password) throws Exception {
		return mvc.perform(post("/api/v1/auth/register").cookie(xsrf)
			.header("X-XSRF-TOKEN", xsrf.getValue())
			.contentType(MediaType.APPLICATION_JSON)
			.content(body(email, password)));
	}

	private ResultActions login(String email, String password) throws Exception {
		return mvc.perform(post("/api/v1/auth/login").cookie(xsrf)
			.header("X-XSRF-TOKEN", xsrf.getValue())
			.param("email", email)
			.param("password", password));
	}

	/** The old token is cleared first and the new one set after it, as a browser applies them. */
	private static Cookie lastXsrfCookie(MvcResult result) {
		return Arrays.stream(result.getResponse().getCookies())
			.filter((cookie) -> cookie.getName().equals("XSRF-TOKEN"))
			.reduce((first, second) -> second)
			.orElseThrow();
	}

	private static String body(String email, String password) {
		return """
				{"email": "%s", "password": "%s"}""".formatted(email, password);
	}

}
