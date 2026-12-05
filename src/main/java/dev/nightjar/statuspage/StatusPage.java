package dev.nightjar.statuspage;

/** A public page of its owner's choosing; see {@link StatusPages}. */
record StatusPage(long id, long userId, String slug, String title, int monitorCount) {

	public String publicPath() {
		return "/status/" + slug;
	}

	/** A monitor on the page. */
	record Entry(long monitorId, boolean showUrl) {
	}

}
