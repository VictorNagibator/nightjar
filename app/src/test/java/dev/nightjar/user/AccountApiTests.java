package dev.nightjar.user;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import dev.nightjar.TestcontainersConfiguration;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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

	@Autowired
	JdbcClient jdbc;

	@Autowired
	LoginThrottle throttle;

	@Autowired
	RegistrationThrottle registrationThrottle;

	private Cookie xsrf;

	@BeforeEach
	void fetchCsrfCookie() throws Exception {
		xsrf = mvc.perform(get("/livez")).andReturn().getResponse().getCookie("XSRF-TOKEN");
		assertThat(xsrf).isNotNull();
	}

	@Test
	void registersLogsInAndOut() throws Exception {
		register(EMAIL, PASSWORD).andExpect(status().isCreated()).andExpect(jsonPath("$.email").value(EMAIL));

		MvcResult login = login("alice@example.com", PASSWORD).andExpect(status().isNoContent()).andReturn();
		Cookie session = lastCookie(login, "SESSION");
		Cookie rotated = lastCookie(login, "XSRF-TOKEN");
		assertThat(rotated.getValue()).isNotEqualTo(xsrf.getValue());

		mvc.perform(get("/api/v1/auth/me").cookie(session))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.email").value(EMAIL));
		mvc.perform(get("/api/v1/monitors").cookie(session)).andExpect(status().isOk());

		mvc.perform(post("/api/v1/auth/logout").cookie(session, rotated).header("X-XSRF-TOKEN", rotated.getValue()))
			.andExpect(status().isNoContent());
		mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(status().isUnauthorized());
	}

	/** A session that exists before login, perhaps planted by an attacker, is not kept. */
	@Test
	void changesSessionIdOnLogin() throws Exception {
		register(EMAIL, PASSWORD);
		MvcResult first = login(EMAIL, PASSWORD).andReturn();
		Cookie session = lastCookie(first, "SESSION");
		Cookie token = lastCookie(first, "XSRF-TOKEN");

		MvcResult second = mvc
			.perform(post("/api/v1/auth/login").cookie(session, token)
				.header("X-XSRF-TOKEN", token.getValue())
				.param("email", EMAIL)
				.param("password", PASSWORD))
			.andExpect(status().isNoContent())
			.andReturn();
		Cookie renewed = lastCookie(second, "SESSION");

		assertThat(renewed.getValue()).isNotEqualTo(session.getValue());
		mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/v1/auth/me").cookie(renewed)).andExpect(status().isOk());
	}

	/** The session table stores the email as the principal name. */
	@Test
	void signsInWithLongEmail() throws Exception {
		String email = "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + ".com";
		register(email, PASSWORD).andExpect(status().isCreated());

		login(email, PASSWORD).andExpect(status().isNoContent());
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
	void refusesEvenTheRightPasswordAfterTooManyFailures() throws Exception {
		register(EMAIL, PASSWORD);
		for (int i = 0; i < 5; i++) {
			login(EMAIL, "wrong password").andExpect(status().isUnauthorized());
		}

		login(EMAIL.toUpperCase(), PASSWORD).andExpect(status().isTooManyRequests())
			.andExpect(header().string("Retry-After", matchesPattern("\\d+")))
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
		// Other accounts are unaffected.
		login("bob@example.com", PASSWORD).andExpect(status().isUnauthorized());
	}

	/** Committed for real: each attempt must see the others' counts. */
	@Test
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	void concurrentAttemptsCannotOvershootTheLimit() throws Exception {
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			List<Future<Integer>> attempts = new ArrayList<>();
			for (int i = 0; i < 30; i++) {
				// From different addresses, so that only the email's limit applies.
				String address = "198.51.100." + i;
				Callable<Integer> attempt = () -> login("racer@example.com", "wrong password", address)
					.andReturn()
					.getResponse()
					.getStatus();
				attempts.add(executor.submit(attempt));
			}
			List<Integer> statuses = new ArrayList<>();
			for (Future<Integer> attempt : attempts) {
				statuses.add(attempt.get());
			}
			assertThat(statuses).filteredOn((status) -> status == 401).hasSize(5);
			assertThat(statuses).filteredOn((status) -> status == 429).hasSize(25);
		}
		finally {
			jdbc.sql("DELETE FROM login_failures").update();
		}
	}

	@Test
	void allowsLoginAgainOnceTheWindowHasPassed() throws Exception {
		register(EMAIL, PASSWORD);
		for (int i = 0; i < 5; i++) {
			login(EMAIL, "wrong password");
		}

		jdbc.sql("UPDATE login_failures SET window_start = window_start - interval '15 minutes'").update();

		login(EMAIL, PASSWORD).andExpect(status().isNoContent());
	}

	@Test
	void successResetsTheEmailCount() throws Exception {
		register(EMAIL, PASSWORD);
		for (int i = 0; i < 4; i++) {
			login(EMAIL, "wrong password");
		}
		login(EMAIL, PASSWORD).andExpect(status().isNoContent());

		for (int i = 0; i < 4; i++) {
			login(EMAIL, "wrong password").andExpect(status().isUnauthorized());
		}
	}

	@Test
	void limitsFailuresPerClientAddress() throws Exception {
		for (int i = 0; i < 20; i++) {
			login("user" + i + "@example.com", PASSWORD, "203.0.113.7").andExpect(status().isUnauthorized());
		}

		login("another@example.com", PASSWORD, "203.0.113.7").andExpect(status().isTooManyRequests());
		login("another@example.com", PASSWORD, "203.0.113.8").andExpect(status().isUnauthorized());
	}

	@Test
	void forgetsExpiredFailures() throws Exception {
		login(EMAIL, "wrong password", "203.0.113.7");
		login("bob@example.com", "wrong password", "203.0.113.8");
		jdbc.sql("UPDATE login_failures SET window_start = window_start - interval '15 minutes'"
				+ " WHERE key_hash IN (SELECT key_hash FROM login_failures LIMIT 2)").update();

		throttle.deleteExpired();

		assertThat(jdbc.sql("SELECT count(*) FROM login_failures").query(Long.class).single()).isEqualTo(2);
	}

	@Test
	void limitsRegistrationsPerClientAddress() throws Exception {
		for (int i = 0; i < 4; i++) {
			register("user" + i + "@example.com", PASSWORD, "2001:db8:1:2::" + i).andExpect(status().isCreated());
		}
		// A taken email counts as well: answers to such attempts reveal who has an account.
		register("user0@example.com", PASSWORD, "2001:db8:1:2::ff").andExpect(status().isConflict());

		register("another@example.com", PASSWORD, "2001:db8:1:2::1").andExpect(status().isTooManyRequests())
			.andExpect(header().string("Retry-After", matchesPattern("\\d+")))
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
		register("another@example.com", PASSWORD, "2001:db8:1:3::1").andExpect(status().isCreated());
	}

	@Test
	void doesNotCountInvalidRegistrations() throws Exception {
		for (int i = 0; i < 10; i++) {
			register("not an email", PASSWORD, "203.0.113.7").andExpect(status().isBadRequest());
		}

		register(EMAIL, PASSWORD, "203.0.113.7").andExpect(status().isCreated());
	}

	@Test
	void allowsRegistrationAgainOnceTheWindowHasPassed() throws Exception {
		for (int i = 0; i < 5; i++) {
			register("user" + i + "@example.com", PASSWORD, "203.0.113.7");
		}
		register(EMAIL, PASSWORD, "203.0.113.7").andExpect(status().isTooManyRequests());

		jdbc.sql("UPDATE registration_attempts SET window_start = window_start - interval '1 hour'").update();

		register(EMAIL, PASSWORD, "203.0.113.7").andExpect(status().isCreated());
		registrationThrottle.deleteExpired();
		assertThat(jdbc.sql("SELECT attempts FROM registration_attempts").query(Integer.class).single()).isOne();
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

	@Test
	void keepsTheTimeZoneChosenAtRegistration() throws Exception {
		registerWithBody(body(EMAIL, PASSWORD, "Asia/Novosibirsk")).andExpect(status().isCreated())
			.andExpect(jsonPath("$.timeZone").value("Asia/Novosibirsk"));
		Cookie session = lastCookie(login(EMAIL, PASSWORD).andReturn(), "SESSION");

		mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(jsonPath("$.timeZone").value("Asia/Novosibirsk"));
	}

	@Test
	void startsInUtcWithoutATimeZone() throws Exception {
		register(EMAIL, PASSWORD).andExpect(jsonPath("$.timeZone").value("UTC"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "Mars/Olympus_Mons", "+03:00", "europe/berlin" })
	void refusesUnknownTimeZones(String zone) throws Exception {
		registerWithBody(body(EMAIL, PASSWORD, zone)).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("timeZone"));
	}

	@Test
	void changesTheTimeZone() throws Exception {
		register(EMAIL, PASSWORD);
		MvcResult login = login(EMAIL, PASSWORD).andReturn();
		Cookie session = lastCookie(login, "SESSION");
		Cookie token = lastCookie(login, "XSRF-TOKEN");

		mvc.perform(put("/api/v1/auth/me").cookie(session, token)
			.header("X-XSRF-TOKEN", token.getValue())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"timeZone\": \"America/Sao_Paulo\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.timeZone").value("America/Sao_Paulo"));
		mvc.perform(get("/api/v1/auth/me").cookie(session))
			.andExpect(jsonPath("$.timeZone").value("America/Sao_Paulo"));

		mvc.perform(put("/api/v1/auth/me").cookie(session, token)
			.header("X-XSRF-TOKEN", token.getValue())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"timeZone\": \"Nowhere\"}")).andExpect(status().isBadRequest());
	}

	private ResultActions registerWithBody(String body) throws Exception {
		return mvc.perform(post("/api/v1/auth/register").cookie(xsrf)
			.header("X-XSRF-TOKEN", xsrf.getValue())
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	private static String body(String email, String password, String timeZone) {
		return "{\"email\": \"%s\", \"password\": \"%s\", \"timeZone\": \"%s\"}".formatted(email, password, timeZone);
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
