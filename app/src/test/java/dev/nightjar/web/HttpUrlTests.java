package dev.nightjar.web;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class HttpUrlTests {

	private final HttpUrl.Validator validator = new HttpUrl.Validator();

	@ParameterizedTest
	@ValueSource(strings = { "http://example.com", "HTTPS://example.com:8443/health?full=1", "http://[2001:db8::1]/",
			"https://пример.рф", "https://пример.рф:8443/цены?город=Томск", "https://example.com/wiki/Тест",
			"http://[2001:db8::1]/Тест" })
	void accepts(String url) {
		assertThat(validator.isValid(url, null)).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "example.com", "/health", "ftp://example.com", "file:///etc/passwd", "http://",
			"http:example.com", "http://user:secret@example.com", "http://example.com:0", "http://example.com:70000",
			"http://exa mple.com", "http://user:пароль@example.com", "ftp://пример.рф", "http://пример.рф:0",
			"http://при мер.рф", "https://straße.de" })
	void rejects(String url) {
		assertThat(validator.isValid(url, null)).isFalse();
	}

}
