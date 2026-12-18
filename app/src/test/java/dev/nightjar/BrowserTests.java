package dev.nightjar;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Dialog;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The pages in a real browser, so that their JavaScript runs: htmx, the CSRF header,
 * charts. MockMvc tests see only the markup the server sends; these catch a script that
 * no longer works, such as after a major update of htmx.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		// The browser talks plain HTTP to the test server.
		properties = "server.servlet.session.cookie.secure=false")
@Import(TestcontainersConfiguration.class)
class BrowserTests {

	private static Playwright playwright;

	private static Browser browser;

	@LocalServerPort
	int port;

	@Autowired
	JdbcClient jdbc;

	private BrowserContext context;

	private Page page;

	private final List<String> scriptErrors = new ArrayList<>();

	@BeforeAll
	static void launch() {
		playwright = Playwright.create();
		browser = playwright.chromium().launch();
	}

	@AfterAll
	static void close() {
		if (playwright != null) {
			playwright.close();
		}
	}

	@BeforeEach
	void open() {
		// Not UTC, so that a time zone taken from the browser can be told apart.
		context = browser.newContext(new Browser.NewContextOptions().setBaseURL("http://localhost:" + port)
			.setTimezoneId("Asia/Novosibirsk"));
		page = context.newPage();
		page.onPageError(scriptErrors::add);
		page.onConsoleMessage((message) -> {
			// Rejected requests are logged too; tests check those through the page.
			if ("error".equals(message.type()) && !message.text().contains("status of 4")
					&& !message.text().startsWith("Response Status Error Code 4")) {
				scriptErrors.add(message.text());
			}
		});
	}

	@AfterEach
	void closeContext() {
		context.close();
		assertThat(scriptErrors).isEmpty();
	}

	@Test
	void registerSignInAndManageAMonitor() {
		String email = "browser-" + UUID.randomUUID() + "@example.com";
		String password = "a long passphrase";

		page.navigate("/register");
		page.getByLabel("Email").fill(email);
		page.getByLabel("Password").fill(password);
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Create account")).click();
		page.waitForURL("**/login?registered**");

		page.getByLabel("Email").fill(email);
		page.getByLabel("Password").fill(password);
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign in")).click();
		page.waitForURL("**/");
		assertThat(page.getByText(email)).isVisible();

		page.getByLabel("Name").fill("Shop");
		page.getByLabel("URL").fill("https://shop.example.com/");
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Add monitor")).click();
		// A new monitor opens its own page.
		page.waitForURL("**/monitors/*");
		assertThat(page.getByRole(AriaRole.HEADING, new Page.GetByRoleOptions().setName("Shop"))).isVisible();
		// Loaded by htmx once the page is shown.
		assertThat(page.getByText("Uptime by hour")).isVisible();
		page.locator(".range button").filter(new Locator.FilterOptions().setHasText("30d")).click();
		assertThat(page.getByText("Uptime by day")).isVisible();
		assertThat(page.locator(".range [aria-pressed=true]")).hasText("30d");

		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Pause")).click();
		assertThat(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Resume"))).isVisible();
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Resume")).click();
		assertThat(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Pause"))).isVisible();

		page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("All monitors")).click();
		assertThat(page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Shop"))).isVisible();

		addMonitor("Blog");
		page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Status pages")).click();
		page.getByLabel("Title").fill("Acme status");
		page.getByLabel("Address").fill("acme-" + UUID.randomUUID().toString().substring(0, 8));
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Create page")).click();
		page.waitForURL("**/status-pages/*");
		assertThat(page.locator("tbody label.plain:not(.inline)")).hasText(new String[] { "Blog", "Shop" });
		page.getByLabel("Blog", new Page.GetByLabelOptions().setExact(true)).check();
		page.getByLabel("Shop", new Page.GetByLabelOptions().setExact(true)).check();
		page.getByLabel("Move Shop up").click();
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Save")).click();
		page.waitForURL("**/status-pages/*?saved");
		assertThat(page.locator("tbody label.plain:not(.inline)")).hasText(new String[] { "Shop", "Blog" });

		// Registration took the browser's time zone.
		page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName(email)).click();
		assertThat(page.getByLabel("Time zone")).hasValue("Asia/Novosibirsk");

		deletingAnUpdateKeepsWhatIsBeingTyped();
	}

	private void deletingAnUpdateKeepsWhatIsBeingTyped() {
		addMonitor("Api");
		long monitor = Long.parseLong(page.url().replaceAll(".*/monitors/(\\d+).*", "$1"));
		long incident = jdbc
			.sql("INSERT INTO incidents (monitor_id, started_at, cause) VALUES (?, now(), 'Timeout') RETURNING id")
			.param(monitor)
			.query(Long.class)
			.single();
		page.onDialog(Dialog::accept);
		page.navigate("/monitors/" + monitor + "/incidents/" + incident);
		Locator text = page.getByLabel("Update", new Page.GetByLabelOptions().setExact(true));
		Locator updates = page.locator(".note-text");
		for (String update : List.of("Back by 15:00", "Back by 16:00")) {
			text.fill(update);
			page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Publish")).click();
			assertThat(updates.first()).hasText(update);
		}

		text.fill("Back by 17:00");
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Delete")).first().click();
		assertThat(updates).hasText(new String[] { "Back by 15:00" });
		assertThat(text).hasValue("Back by 17:00");

		// Already deleted elsewhere, such as in another tab.
		jdbc.sql("DELETE FROM incident_notes WHERE incident_id = ?").param(incident).update();
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Delete")).click();
		assertThat(updates).hasCount(0);
		assertThat(text).hasValue("Back by 17:00");
		assertThat(page.getByText("Not found")).hasCount(0);
	}

	/** The login form gets a field for the code and keeps the password typed before. */
	@Test
	void turnsOnTwoFactorAuthenticationAndSignsInWithIt() {
		String email = "browser-" + UUID.randomUUID() + "@example.com";
		String password = "a long passphrase";
		page.navigate("/register");
		page.getByLabel("Email").fill(email);
		page.getByLabel("Password").fill(password);
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Create account")).click();
		page.waitForURL("**/login?registered**");
		page.getByLabel("Email").fill(email);
		page.getByLabel("Password").fill(password);
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign in")).click();
		page.waitForURL("**/");

		page.navigate("/account");
		page.getByLabel("Your password, to set it up").fill(password);
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Set up")).click();
		Locator qrCode = page.getByAltText("QR code with the key below");
		assertThat(qrCode).isVisible();
		// Drawn, rather than refused by the Content Security Policy.
		assertThat((int) qrCode.evaluate("(image) => image.decode().then(() => image.naturalWidth)")).isPositive();
		String key = page.locator("#two-factor form code").textContent();
		page.getByLabel("Code from the app").fill(AuthenticatorApp.code(key));
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Turn on")).click();
		assertThat(page.locator(".codes li")).hasCount(10);
		String recoveryCode = page.locator(".codes li").first().textContent();

		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign out")).click();
		page.waitForURL("**/login");
		page.getByLabel("Email").fill(email);
		page.getByLabel("Password").fill(password);
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign in")).click();
		page.getByLabel("Code").fill(recoveryCode);
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign in")).click();
		page.waitForURL("**/");
		assertThat(page.getByText(email)).isVisible();
	}

	private void addMonitor(String name) {
		page.navigate("/");
		page.getByLabel("Name").fill(name);
		page.getByLabel("URL").fill("https://" + name.toLowerCase() + ".example.com/");
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Add monitor")).click();
		page.waitForURL("**/monitors/*");
	}

	/** Without method="post" the browser itself would send the form as a GET, password and all. */
	@Test
	void keepsThePasswordOutOfTheAddressWithoutScripts() {
		try (BrowserContext plain = browser.newContext(new Browser.NewContextOptions()
			.setBaseURL("http://localhost:" + port)
			.setJavaScriptEnabled(false))) {
			Page login = plain.newPage();
			login.navigate("/login");
			login.getByLabel("Email").fill("somebody@example.com");
			login.getByLabel("Password").fill("a-secret-passphrase");
			var request = login.waitForRequest("**/login*", () -> login
				.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign in")).click());
			assertThat(request.method()).isEqualTo("POST");
			assertThat(request.url()).doesNotContain("a-secret-passphrase");
		}
	}

	/** Swagger UI runs under the same Content Security Policy as the pages. */
	@Test
	void showsTheApiInSwaggerUi() {
		page.navigate("/swagger-ui.html");
		assertThat(page.getByRole(AriaRole.HEADING, new Page.GetByRoleOptions().setName("Nightjar API")))
			.isVisible();
		assertThat(page.getByText("/api/v1/monitors").first()).isVisible();
	}

	@Test
	void showsWhyAFormWasRejected() {
		page.navigate("/login");
		page.getByLabel("Email").fill("nobody@example.com");
		page.getByLabel("Password").fill("not the password");
		page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign in")).click();
		// Proves that htmx sent the CSRF header: without it the answer is 403, not this.
		assertThat(page.locator("#login-alert")).containsText("Invalid email or password");
		assertThat(page).hasURL("http://localhost:" + port + "/login");
	}

}
