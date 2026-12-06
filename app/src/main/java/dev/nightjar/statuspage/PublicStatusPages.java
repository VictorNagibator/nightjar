package dev.nightjar.statuspage;

import java.util.concurrent.TimeUnit;

import dev.nightjar.web.ClientNetwork;
import dev.nightjar.web.PageController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.ui.Model;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Status pages as anyone sees them, without signing in. The same for every visitor, so
 * that browsers and proxies may cache them; see {@link PublicPageSecurity}.
 */
@PageController
class PublicStatusPages {

	private final PublicStatusCache cache;

	private final PublicRequestLimiter limiter;

	private final StatusPageProperties properties;

	PublicStatusPages(PublicStatusCache cache, PublicRequestLimiter limiter, StatusPageProperties properties) {
		this.cache = cache;
		this.limiter = limiter;
		this.properties = properties;
	}

	@GetMapping(PublicPageSecurity.PATH_PREFIX + "{slug}")
	String show(@PathVariable String slug, HttpServletRequest request, HttpServletResponse response, Model model) {
		long retryAfter = limiter.acquire(ClientNetwork.of(request));
		if (retryAfter > 0) {
			var ex = new ErrorResponseException(HttpStatus.TOO_MANY_REQUESTS,
					ProblemDetail.forStatus(HttpStatus.TOO_MANY_REQUESTS), null);
			ex.getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(retryAfter));
			throw ex;
		}
		// Anything that is not a valid address cannot be a page: no need to look it up.
		if (!slug.matches(StatusPageForm.SLUG)) {
			throw new ErrorResponseException(HttpStatus.NOT_FOUND);
		}
		PublicStatus status = cache.get(slug).orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
		response.setHeader(HttpHeaders.CACHE_CONTROL,
				CacheControl.maxAge(properties.cacheTtl().toSeconds(), TimeUnit.SECONDS).cachePublic().getHeaderValue());
		model.addAttribute("slug", slug);
		model.addAttribute("status", status);
		// Every time on the page in the owner's zone, like its days.
		model.addAttribute("timeZone", status.timeZone());
		model.addAttribute("refreshSeconds", properties.cacheTtl().toSeconds());
		return "statuspage/public";
	}

}
