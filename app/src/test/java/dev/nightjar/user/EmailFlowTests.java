package dev.nightjar.user;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.nightjar.TestcontainersConfiguration;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static dev.nightjar.Xsrf.xsrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Confirming an address and resetting a password, with a mail server that keeps what it is sent. */
@SpringBootTest(properties = "nightjar.mail.base-url=https://nightjar.example.com")
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, EmailFlowTests.Mail.class })
class EmailFlowTests {

	private static final String EMAIL = "carol@mail.example.com";

	private static final String PASSWORD = "a long passphrase";

	private static final Pattern LINK = Pattern.compile("https://nightjar\\.example\\.com(/[a-z/-]+)\\?token=([\\w-]+)");

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	Mail mail;

	@BeforeEach
	@AfterEach
	void cleanUp() {
		jdbc.sql("DELETE FROM users WHERE email LIKE '%@mail.example.com'").update();
		jdbc.sql("DELETE FROM registration_attempts").update();
		jdbc.sql("DELETE FROM login_failures").update();
		mail.sent.clear();
		mail.gate = new CountDownLatch(0);
	}

	@Test
	void signsInOnlyOnceTheEmailIsConfirmed() throws Exception {
		register().andExpect(status().isCreated()).andExpect(jsonPath("$.emailVerified").value(false));
		login(PASSWORD).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.detail").value(containsString("Confirm your email")));

		Link link = onlyLink(EMAIL);
		assertThat(link.path()).isEqualTo("/verify-email");
		// Opening the link changes nothing: a mail scanner may open it.
		mvc.perform(get(link.path()).param("token", link.token())).andExpect(status().isOk());
		login(PASSWORD).andExpect(status().isForbidden());

		mvc.perform(htmx(post("/verify-email")).with(xsrf()).param("token", link.token()))
			.andExpect(header().string("HX-Redirect", "/login?verified"));
		login(PASSWORD).andExpect(status().isNoContent());

		mvc.perform(htmx(post("/verify-email")).with(xsrf()).param("token", link.token()))
			.andExpect(status().isUnprocessableContent());
	}

	@Test
	void askingAboutUnknownAddressesSendsNothingAndRevealsNothing() throws Exception {
		mvc.perform(htmx(post("/password-reset")).with(xsrf()).param("email", "nobody@mail.example.com"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("If the address has an account")));
		mvc.perform(htmx(post("/verify-email/resend")).with(xsrf()).param("email", "nobody@mail.example.com"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("If an account with this address awaits confirmation")));

		assertNothingMoreSent(0);
	}

	/** How long the answer takes must not tell whether a message went out. */
	@Test
	void answersBeforeTheMailServerDoes() throws Exception {
		register();
		mvc.perform(htmx(post("/verify-email")).with(xsrf()).param("token", onlyLink(EMAIL).token()));
		mail.sent.clear();
		mail.gate = new CountDownLatch(1);
		long start = System.nanoTime();

		mvc.perform(htmx(post("/password-reset")).with(xsrf()).param("email", EMAIL))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("If the address has an account")));

		assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
		assertThat(mail.sent).isEmpty();
		mail.gate.countDown();
		assertThat(onlyLink(EMAIL).path()).isEqualTo("/password-reset/confirm");
	}

	@Test
	void sendsAnotherLinkOnlyAfterAWhile() throws Exception {
		register();
		mvc.perform(htmx(post("/verify-email/resend")).with(xsrf()).param("email", EMAIL)).andExpect(status().isOk());

		assertNothingMoreSent(1);
	}

	@Test
	void resetsAForgottenPassword() throws Exception {
		register();
		mvc.perform(htmx(post("/verify-email")).with(xsrf()).param("token", onlyLink(EMAIL).token()));
		mail.sent.clear();
		Cookie session = login(PASSWORD).andReturn().getResponse().getCookie("SESSION");
		mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(status().isOk());

		mvc.perform(htmx(post("/password-reset")).with(xsrf()).param("email", "CAROL@mail.example.com"))
			.andExpect(status().isOk());
		Link link = onlyLink(EMAIL);
		assertThat(link.path()).isEqualTo("/password-reset/confirm");

		mvc.perform(htmx(post(link.path())).with(xsrf()).param("token", link.token()).param("password", "short"))
			.andExpect(status().isUnprocessableContent());
		mvc.perform(htmx(post(link.path())).with(xsrf()).param("token", link.token())
			.param("password", "another long passphrase")).andExpect(header().string("HX-Redirect", "/login?reset"));

		// Whoever was signed in with the old password is signed out.
		mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(status().isUnauthorized());
		login(PASSWORD).andExpect(status().isUnauthorized());
		login("another long passphrase").andExpect(status().isNoContent());
		mvc.perform(htmx(post(link.path())).with(xsrf()).param("token", link.token())
			.param("password", "yet another passphrase")).andExpect(status().isUnprocessableContent());
	}

	@Test
	void aPasswordResetConfirmsTheAddressToo() throws Exception {
		register();
		mail.sent.clear();
		mvc.perform(htmx(post("/password-reset")).with(xsrf()).param("email", EMAIL));
		Link link = onlyLink(EMAIL);

		mvc.perform(htmx(post(link.path())).with(xsrf()).param("token", link.token())
			.param("password", "another long passphrase"));

		login("another long passphrase").andExpect(status().isNoContent());
	}

	/** Whoever locked the account out by guessing does not keep its owner out after a reset. */
	@Test
	void aPasswordResetLiftsTheLockout() throws Exception {
		register();
		mvc.perform(htmx(post("/verify-email")).with(xsrf()).param("token", onlyLink(EMAIL).token()));
		mail.sent.clear();
		for (int i = 0; i < 5; i++) {
			login("a wrong guess").andExpect(status().isUnauthorized());
		}
		login(PASSWORD).andExpect(status().isTooManyRequests());

		mvc.perform(htmx(post("/password-reset")).with(xsrf()).param("email", EMAIL));
		Link link = onlyLink(EMAIL);
		mvc.perform(htmx(post(link.path())).with(xsrf()).param("token", link.token())
			.param("password", "another long passphrase"));

		login("another long passphrase").andExpect(status().isNoContent());
	}

	@Test
	void refusesUnknownTokens() throws Exception {
		mvc.perform(htmx(post("/verify-email")).with(xsrf()).param("token", "made-up"))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(containsString("expired or was already used")));
	}

	@Test
	void signInPageOffersTheLinks() throws Exception {
		mvc.perform(get("/login"))
			.andExpect(content().string(containsString("Forgot your password?")));
	}

	private ResultActions register() throws Exception {
		return mvc.perform(post("/api/v1/auth/register").with(xsrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"email\": \"%s\", \"password\": \"%s\"}".formatted(EMAIL, PASSWORD)));
	}

	private ResultActions login(String password) throws Exception {
		return mvc.perform(post("/api/v1/auth/login").with(xsrf()).param("email", EMAIL).param("password", password));
	}

	/** Messages go out in the background: gives a late one the time to arrive. */
	private void assertNothingMoreSent(int count) {
		await().during(Duration.ofMillis(500))
			.atMost(Duration.ofSeconds(2))
			.untilAsserted(() -> assertThat(mail.sent).hasSize(count));
	}

	private Link onlyLink(String to) {
		await().atMost(Duration.ofSeconds(5)).until(() -> !mail.sent.isEmpty());
		assertThat(mail.sent).hasSize(1);
		SimpleMailMessage message = mail.sent.getFirst();
		assertThat(message.getTo()).containsExactly(to);
		Matcher matcher = LINK.matcher(message.getText());
		assertThat(matcher.find()).as(message.getText()).isTrue();
		return new Link(matcher.group(1), matcher.group(2));
	}

	private static MockHttpServletRequestBuilder htmx(MockHttpServletRequestBuilder request) {
		return request.header("HX-Request", "true");
	}

	record Link(String path, String token) {
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class Mail {

		final List<SimpleMailMessage> sent = new CopyOnWriteArrayList<>();

		/** Holds messages back, like a slow mail server, until it opens. */
		volatile CountDownLatch gate = new CountDownLatch(0);

		@Bean
		MailSender mailSender() {
			return new MailSender() {

				@Override
				public void send(SimpleMailMessage... messages) {
					try {
						gate.await(10, TimeUnit.SECONDS);
					}
					catch (InterruptedException ex) {
						Thread.currentThread().interrupt();
					}
					sent.addAll(List.of(messages));
				}

			};
		}

	}

}
