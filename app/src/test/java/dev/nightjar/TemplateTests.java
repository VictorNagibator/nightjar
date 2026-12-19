package dev.nightjar;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import static org.assertj.core.api.Assertions.assertThat;

/** Rules that every template has to keep. */
class TemplateTests {

	private static final Pattern FORM = Pattern.compile("<form\\b[^>]*>");

	/**
	 * A form sent before htmx has loaded goes out the browser's own way. By default that is
	 * a GET, which puts every field, passwords included, in the address.
	 */
	@Test
	void everyFormIsPosted() throws IOException {
		List<String> forms = new ArrayList<>();
		for (Resource template : new PathMatchingResourcePatternResolver()
			.getResources("classpath:/templates/**/*.html")) {
			FORM.matcher(template.getContentAsString(StandardCharsets.UTF_8))
				.results()
				.forEach((form) -> forms.add(template.getFilename() + ": " + form.group()));
		}
		assertThat(forms).isNotEmpty().allMatch((form) -> form.contains("method=\"post\""));
	}

}
