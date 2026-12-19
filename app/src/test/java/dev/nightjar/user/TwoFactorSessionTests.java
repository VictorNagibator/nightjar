package dev.nightjar.user;

import java.time.Instant;
import java.util.Arrays;

import dev.nightjar.TestcontainersConfiguration;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import static dev.nightjar.Xsrf.xsrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Commits for real: sessions are stored in transactions of their own, which would wait
 * for a transaction of the test forever.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class TwoFactorSessionTests {

	private static final String EMAIL = "owner@two-factor.example.com";

	private static final String OTHER = "neighbour@two-factor.example.com";

	private static final String PASSWORD = "correct horse battery";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TwoFactor twoFactor;

	@Autowired
	PasswordEncoder passwordEncoder;

	@BeforeEach
	@AfterEach
	void cleanUp() {
		jdbc.sql("DELETE FROM users WHERE email LIKE '%@two-factor.example.com'").update();
		jdbc.sql("DELETE FROM spring_session WHERE principal_name LIKE '%@two-factor.example.com'").update();
		jdbc.sql("DELETE FROM login_failures").update();
	}

	/** Whoever stole the password before may be signed in already. */
	@Test
	void turningItOnEndsTheOtherSessions() throws Exception {
		long user = addUser(EMAIL);
		addUser(OTHER);
		Cookie elsewhere = login(EMAIL);
		Cookie session = login(EMAIL);
		Cookie neighbour = login(OTHER);
		byte[] secret = twoFactor.begin(user).orElseThrow();

		confirm(session, "nonsense").andExpect(status().isUnprocessableContent());
		mvc.perform(get("/api/v1/auth/me").cookie(elsewhere)).andExpect(status().isOk());

		confirm(session, Totp.code(secret, Totp.step(Instant.now()))).andExpect(status().isOk());

		mvc.perform(get("/api/v1/auth/me").cookie(elsewhere)).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(status().isOk());
		mvc.perform(get("/api/v1/auth/me").cookie(neighbour)).andExpect(status().isOk());
	}

	/** Not with {@code xsrf()}, which replaces the other cookies. */
	private ResultActions confirm(Cookie session, String code) throws Exception {
		return mvc.perform(post("/account/two-factor/confirm").cookie(session, new Cookie("XSRF-TOKEN", "test-token"))
			.header("X-XSRF-TOKEN", "test-token")
			.param("code", code));
	}

	private long addUser(String email) {
		return jdbc.sql("""
				INSERT INTO users (email, password_hash, email_verified_at) VALUES (?, ?, now()) RETURNING id""")
			.params(email, passwordEncoder.encode(PASSWORD))
			.query(Long.class)
			.single();
	}

	private Cookie login(String email) throws Exception {
		MvcResult result = mvc
			.perform(post("/api/v1/auth/login").with(xsrf()).param("email", email).param("password", PASSWORD))
			.andExpect(status().isNoContent())
			.andReturn();
		// A cookie may be cleared and then set again: the last one wins, as in a browser.
		return Arrays.stream(result.getResponse().getCookies())
			.filter((cookie) -> cookie.getName().equals("SESSION"))
			.reduce((first, second) -> second)
			.orElseThrow();
	}

}
