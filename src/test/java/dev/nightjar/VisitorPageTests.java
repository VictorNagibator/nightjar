package dev.nightjar;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import static dev.nightjar.Xsrf.xsrf;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Pages for visitors who have not signed in. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class VisitorPageTests {

	@Autowired
	MockMvc mvc;

	@Test
	void sendsVisitorsToTheLoginPage() throws Exception {
		mvc.perform(get("/")).andExpect(status().isFound()).andExpect(redirectedUrl("/login"));
		mvc.perform(htmx(get("/monitors/1/stats-panel")))
			.andExpect(status().isUnauthorized())
			.andExpect(header().string("HX-Redirect", "/login"));
		mvc.perform(get("/api/v1/monitors"))
			.andExpect(status().isUnauthorized())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
		mvc.perform(get("/login")).andExpect(status().isOk()).andExpect(content().string(containsString("Sign in")));
	}

	@Test
	void showsLoginErrorsInTheForm() throws Exception {
		mvc.perform(htmx(post("/api/v1/auth/login")).with(xsrf())
			.param("email", "nobody@example.com")
			.param("password", "wrong password"))
			.andExpect(status().isUnauthorized())
			.andExpect(content().string("<p class=\"alert\" role=\"alert\">Invalid email or password</p>"));
	}

	@Test
	void registersThroughTheForm() throws Exception {
		mvc.perform(htmx(post("/register")).with(xsrf()).param("email", "new").param("password", "short"))
			.andExpect(status().isUnprocessableContent())
			.andExpect(content().string(allOf(containsString("aria-invalid=\"true\""),
					containsString("must be a well-formed email address"))));

		mvc.perform(htmx(post("/register")).with(xsrf())
			.param("email", "new@example.com")
			.param("password", "correct horse battery"))
			.andExpect(status().isOk())
			.andExpect(header().string("HX-Redirect", "/login?registered"));

		mvc.perform(htmx(post("/register")).with(xsrf())
			.param("email", "NEW@example.com")
			.param("password", "correct horse battery"))
			.andExpect(status().isConflict())
			.andExpect(content().string(containsString("This email is already registered")));
	}

	private static MockHttpServletRequestBuilder htmx(MockHttpServletRequestBuilder request) {
		return request.header("HX-Request", "true");
	}

}
