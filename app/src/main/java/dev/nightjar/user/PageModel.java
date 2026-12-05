package dev.nightjar.user;

import dev.nightjar.web.PageController;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** What the page layout shows about the signed-in user, on every page of any module. */
@ControllerAdvice(annotations = PageController.class)
class PageModel {

	/** Null on pages for visitors. */
	@ModelAttribute("userEmail")
	String userEmail(@AuthenticationPrincipal UserPrincipal user) {
		return (user != null) ? user.getUsername() : null;
	}

}
