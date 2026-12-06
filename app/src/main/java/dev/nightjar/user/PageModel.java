package dev.nightjar.user;

import dev.nightjar.web.PageController;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** What the page layout shows about the signed-in user, on every page of any module. */
@ControllerAdvice(annotations = PageController.class)
class PageModel {

	private final UserTimeZones timeZones;

	PageModel(UserTimeZones timeZones) {
		this.timeZones = timeZones;
	}

	/** Null on pages for visitors. */
	@ModelAttribute("userEmail")
	String userEmail(@AuthenticationPrincipal UserPrincipal user) {
		return (user != null) ? user.getUsername() : null;
	}

	/**
	 * The zone in which the page shows times. Null on pages for visitors, which use the
	 * browser's, unless the page sets one itself.
	 */
	@ModelAttribute("timeZone")
	String timeZone(@AuthenticationPrincipal UserPrincipal user) {
		return (user != null) ? timeZones.of(user.id()).getId() : null;
	}

}
