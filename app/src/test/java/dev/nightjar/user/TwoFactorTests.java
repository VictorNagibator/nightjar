package dev.nightjar.user;

import java.time.Instant;
import java.util.List;

import dev.nightjar.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import static dev.nightjar.Xsrf.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class TwoFactorTests {

	private static final String EMAIL = "dora@example.com";

	private static final String PASSWORD = "correct horse battery";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TwoFactor twoFactor;

	@Autowired
	LoginThrottle throttle;

	@Autowired
	PasswordEncoder passwordEncoder;

	/** Taken once per test: the codes must not change should it run into the next step. */
	private long now;

	private long user;

	private byte[] secret;

	private List<String> recoveryCodes;

	@BeforeEach
	void turnOn() {
		user = jdbc.sql("""
				INSERT INTO users (email, password_hash, email_verified_at) VALUES (?, ?, now()) RETURNING id""")
			.params(EMAIL, passwordEncoder.encode(PASSWORD))
			.query(Long.class)
			.single();
		secret = twoFactor.begin(user).orElseThrow();
		// Only now: starting the application and hashing the password may take steps.
		now = Totp.step(Instant.now());
		recoveryCodes = twoFactor.confirm(user, code(-1), "none").orElseThrow();
	}

	@Test
	void signsInWithACodeFromTheApp() throws Exception {
		login(PASSWORD, null).andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.codeRequired").value(true));

		login(PASSWORD, code(0)).andExpect(status().isNoContent());
		// Whoever watched the code being typed cannot use it again.
		login(PASSWORD, code(0)).andExpect(status().isUnauthorized());
		login(PASSWORD, code(1)).andExpect(status().isNoContent());
	}

	@Test
	void signsInWithEachRecoveryCodeOnce() throws Exception {
		assertThat(recoveryCodes).hasSize(10).doesNotHaveDuplicates();

		login(PASSWORD, recoveryCodes.getFirst().toUpperCase()).andExpect(status().isNoContent());
		login(PASSWORD, recoveryCodes.getFirst()).andExpect(status().isUnauthorized());
		login(PASSWORD, recoveryCodes.getLast().replace("-", " ")).andExpect(status().isNoContent());
		assertThat(twoFactor.recoveryCodesLeft(user)).isEqualTo(8);
	}

	/** Nothing about the second factor shows to someone without the password. */
	@Test
	void checksThePasswordFirst() throws Exception {
		login("wrong password", code(0)).andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.detail").value("Invalid email or password"))
			.andExpect(jsonPath("$.codeRequired").doesNotExist());
		login(PASSWORD, code(0)).andExpect(status().isNoContent());
	}

	@Test
	void limitsGuessesAtTheCode() throws Exception {
		// Being asked for the code is no failure.
		for (int i = 0; i < 10; i++) {
			login(PASSWORD, null).andExpect(status().isUnauthorized());
		}
		for (int i = 0; i < 5; i++) {
			login(PASSWORD, "not it").andExpect(status().isUnauthorized());
		}

		login(PASSWORD, code(0)).andExpect(status().isTooManyRequests());
	}

	/** Whoever holds the mailbox can reset the password again and again. */
	@Test
	void limitsGuessesAtTheCodeAcrossPasswordResets() throws Exception {
		for (int i = 0; i < 5; i++) {
			login(PASSWORD, "not it").andExpect(status().isUnauthorized());
		}
		// What a password reset does.
		throttle.forgetEmail(EMAIL);

		login(PASSWORD, code(0)).andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
	}

	@Test
	void aRightCodeForgetsTheWrongOnes() throws Exception {
		for (int i = 0; i < 4; i++) {
			login(PASSWORD, "not it").andExpect(status().isUnauthorized());
		}
		login(PASSWORD, code(0)).andExpect(status().isNoContent());

		login(PASSWORD, "not it").andExpect(status().isUnauthorized());
		login(PASSWORD, code(1)).andExpect(status().isNoContent());
	}

	@Test
	void asksForTheCodeInTheLoginForm() throws Exception {
		mvc.perform(loginRequest(PASSWORD, null).header("HX-Request", "true"))
			.andExpect(status().isUnauthorized())
			.andExpect(content().string(allOf(containsString("role=\"alert\""), containsString("name=\"code\""))));
	}

	@Test
	void asksForNoCodeUntilTheSetupIsFinished() throws Exception {
		twoFactor.disable(user);
		assertThat(twoFactor.begin(user)).isPresent();

		assertThat(twoFactor.confirm(user, "000000x", "none")).isEmpty();
		login(PASSWORD, null).andExpect(status().isNoContent());
	}

	@Test
	void doesNotReplaceTheSecretOnceItIsOn() {
		assertThat(twoFactor.begin(user)).isEmpty();
		assertThat(twoFactor.confirm(user, code(0), "none")).isEmpty();
	}

	@Test
	void turnsItOnAndOffOnlyWithThePassword() throws Exception {
		var signedIn = user(new UserPrincipal(user, EMAIL, null));
		mvc.perform(post("/account/two-factor/disable").with(signedIn).with(xsrf()).param("password", "wrong password"))
			.andExpect(status().isForbidden())
			.andExpect(content().string(containsString("The password is wrong")));
		assertThat(twoFactor.enabled(user)).isTrue();
		mvc.perform(post("/account/two-factor/disable").with(signedIn).with(xsrf()).param("password", PASSWORD))
			.andExpect(status().isOk());
		assertThat(twoFactor.enabled(user)).isFalse();

		mvc.perform(post("/account/two-factor").with(signedIn).with(xsrf())).andExpect(status().isForbidden());
		mvc.perform(post("/account/two-factor").with(signedIn).with(xsrf()).param("password", PASSWORD))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("data:image/svg+xml")));
		mvc.perform(post("/account/two-factor/confirm").with(signedIn).with(xsrf()).param("code", "nonsense"))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(containsString("name=\"code\"")));
		assertThat(twoFactor.enabled(user)).isFalse();
	}

	@Test
	void replacesTheRecoveryCodesOnlyWithThePassword() throws Exception {
		var signedIn = user(new UserPrincipal(user, EMAIL, null));
		mvc.perform(post("/account/two-factor/recovery-codes").with(signedIn).with(xsrf())
			.param("password", "wrong password")).andExpect(status().isForbidden());
		login(PASSWORD, recoveryCodes.get(0)).andExpect(status().isNoContent());

		mvc.perform(post("/account/two-factor/recovery-codes").with(signedIn).with(xsrf()).param("password", PASSWORD))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("no longer work")));

		assertThat(twoFactor.recoveryCodesLeft(user)).isEqualTo(10);
		login(PASSWORD, recoveryCodes.get(1)).andExpect(status().isUnauthorized());
		List<String> renewed = twoFactor.renewRecoveryCodes(user).orElseThrow();
		login(PASSWORD, renewed.getFirst()).andExpect(status().isNoContent());

		twoFactor.disable(user);
		assertThat(twoFactor.renewRecoveryCodes(user)).isEmpty();
	}

	/** Else a stolen session could finish a setup that the owner left, and lock the owner out. */
	@Test
	void doesNotShowTheKeyAgainWithoutThePassword() throws Exception {
		twoFactor.disable(user);
		secret = twoFactor.begin(user).orElseThrow();

		confirm("nonsense").andExpect(status().isUnprocessableContent())
			.andExpect(content().string(not(containsString("data:image/svg+xml"))))
			.andExpect(content().string(not(containsString("Key:"))));

		confirm(code(0)).andExpect(status().isOk()).andExpect(content().string(containsString("recovery codes")));
		assertThat(twoFactor.enabled(user)).isTrue();
	}

	@Test
	void refusesToFinishASetupLeftForLong() throws Exception {
		twoFactor.disable(user);
		secret = twoFactor.begin(user).orElseThrow();
		jdbc.sql("UPDATE two_factor SET started_at = started_at - interval '15 minutes' WHERE user_id = ?")
			.param(user)
			.update();

		confirm(code(0)).andExpect(status().isUnprocessableContent())
			.andExpect(content().string(containsString("expired")));
		assertThat(twoFactor.enabled(user)).isFalse();

		secret = twoFactor.begin(user).orElseThrow();
		confirm(code(0)).andExpect(status().isOk());
		assertThat(twoFactor.enabled(user)).isTrue();
	}

	@Test
	void limitsGuessesAtTheCodeThatFinishesASetup() throws Exception {
		twoFactor.disable(user);
		secret = twoFactor.begin(user).orElseThrow();
		for (int i = 0; i < 5; i++) {
			confirm("nonsense").andExpect(status().isUnprocessableContent());
		}

		confirm(code(0)).andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
		assertThat(twoFactor.enabled(user)).isFalse();
	}

	/** Else a stolen session could keep the owner from signing in. */
	@Test
	void countsNoCodesWithoutASetup() throws Exception {
		for (int i = 0; i < 6; i++) {
			confirm("nonsense").andExpect(status().isOk());
		}

		login(PASSWORD, code(0)).andExpect(status().isNoContent());
	}

	private ResultActions confirm(String code) throws Exception {
		return mvc.perform(post("/account/two-factor/confirm").with(user(new UserPrincipal(user, EMAIL, null)))
			.with(xsrf())
			.param("code", code));
	}

	/** @param offset in steps from when it was turned on; one either way is accepted */
	private String code(int offset) {
		return Totp.code(secret, now + offset);
	}

	private ResultActions login(String password, String code) throws Exception {
		return mvc.perform(loginRequest(password, code));
	}

	private static MockHttpServletRequestBuilder loginRequest(String password, String code) {
		MockHttpServletRequestBuilder request = post("/api/v1/auth/login").with(xsrf())
			.param("email", EMAIL)
			.param("password", password);
		return (code != null) ? request.param("code", code) : request;
	}

}
