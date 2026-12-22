package dev.nightjar.statuspage;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * The settings of a status page as the forms post them. The monitors are absent from the
 * form that creates a page.
 * @param slug the last part of the page's address; letters are lower-cased
 * @param monitor the monitors to show, in this order
 * @param showUrl the monitors whose address to show as well
 */
record StatusPageForm(@NotBlank @Size(max = 100) String title,
		@NotBlank @Pattern(regexp = SLUG, message = SLUG_RULE) String slug,
		List<Long> monitor, List<Long> showUrl) {

	static final String SLUG = "[a-z0-9][a-z0-9-]{1,38}[a-z0-9]";

	static final String SLUG_RULE = "use 3 to 40 lower-case letters, digits and hyphens, not at either end";

	StatusPageForm {
		title = (title != null) ? title.strip() : null;
		slug = (slug != null) ? slug.strip().toLowerCase(Locale.ROOT) : null;
		monitor = ids(monitor);
		showUrl = ids(showUrl);
	}

	/** Without blanks and repeats. */
	private static List<Long> ids(List<Long> ids) {
		return (ids != null) ? ids.stream().filter(Objects::nonNull).distinct().toList() : List.of();
	}

}
