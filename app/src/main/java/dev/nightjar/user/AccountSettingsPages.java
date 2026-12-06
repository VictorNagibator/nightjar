package dev.nightjar.user;

import java.time.ZoneId;
import java.util.List;
import java.util.stream.Stream;

import dev.nightjar.web.PageController;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;

/** The signed-in user's own account. */
@PageController
class AccountSettingsPages {

	/** Regions and cities, as browsers name them; not the aliases kept for compatibility. */
	static final List<String> TIME_ZONES = ZoneId.getAvailableZoneIds()
		.stream()
		.filter((id) -> id.equals("UTC") || (id.matches("(Africa|America|Antarctica|Arctic|Asia|Atlantic|Australia"
				+ "|Europe|Indian|Pacific)/[A-Za-z_/-]+")))
		.sorted()
		.toList();

	private final UserAccounts accounts;

	AccountSettingsPages(UserAccounts accounts) {
		this.accounts = accounts;
	}

	@GetMapping("/account")
	String show(@AuthenticationPrincipal UserPrincipal user, Model model) {
		return form(model, accounts.of(user.id()).getId(), false);
	}

	@PostMapping("/account")
	String save(@AuthenticationPrincipal UserPrincipal user, @Valid @ModelAttribute AccountSettings settings,
			BindingResult binding, HttpServletResponse response, Model model) {
		if (binding.hasErrors()) {
			response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
			model.addAttribute("error", "Choose a time zone from the list.");
			return form(model, accounts.of(user.id()).getId(), false) + " :: form";
		}
		accounts.changeTimeZone(user.id(), ZoneId.of(settings.timeZone()));
		return form(model, settings.timeZone(), true) + " :: form";
	}

	private static String form(Model model, String selected, boolean saved) {
		model.addAttribute("selected", selected);
		model.addAttribute("zones", TIME_ZONES.contains(selected) ? TIME_ZONES
				: Stream.concat(Stream.of(selected), TIME_ZONES.stream()).toList());
		model.addAttribute("saved", saved);
		return "user/account";
	}

}
