package dev.nightjar.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class AsciiUrlTests {

	@ParameterizedTest
	@CsvSource({ "https://пример.рф, https://xn--e1afmkfd.xn--p1ai",
			"https://пример.рф:8443/a?b#c, https://xn--e1afmkfd.xn--p1ai:8443/a?b#c",
			"https://example.com/wiki/Тест, https://example.com/wiki/%D0%A2%D0%B5%D1%81%D1%82",
			"https://example.com/%D0%A2?q=é, https://example.com/%D0%A2?q=%C3%A9",
			"https://example.com/😀, https://example.com/%F0%9F%98%80",
			"http://[2001:db8::1]:8080/Тест, http://[2001:db8::1]:8080/%D0%A2%D0%B5%D1%81%D1%82",
			"https://example.com/straße, https://example.com/stra%C3%9Fe" })
	void encodesWhatIsNotAscii(String url, String expected) {
		assertThat(AsciiUrl.of(url)).isEqualTo(expected);
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://EXAMPLE.com/a%20b?c=d", "http://[2001:db8::1]:8080/", "not a url" })
	void leavesAsciiAsItIs(String url) {
		assertThat(AsciiUrl.of(url)).isSameAs(url);
	}

	@Test
	void refusesHostsThatCannotBeNames() {
		assertThatIllegalArgumentException().isThrownBy(() -> AsciiUrl.of("https://" + "ф".repeat(70) + ".рф"));
	}

	/** Java would ask strasse.de, a browser asks xn--strae-oqa.de. */
	@ParameterizedTest
	@ValueSource(strings = { "https://straße.de", "https://βόλος.gr", "https://a\u200Db.com" })
	void refusesHostsThatWouldBecomeAnother(String url) {
		assertThatIllegalArgumentException().isThrownBy(() -> AsciiUrl.of(url));
	}

	/** Such addresses were accepted before the host was looked at here. */
	@Test
	void leavesAnAsciiHostAsItIs() {
		String host = "a".repeat(64) + ".com";
		assertThat(AsciiUrl.of("https://" + host + "/é")).isEqualTo("https://" + host + "/%C3%A9");
	}

}
