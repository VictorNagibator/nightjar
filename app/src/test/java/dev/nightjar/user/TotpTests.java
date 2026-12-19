package dev.nightjar.user;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class TotpTests {

	/** The last six of the eight digits in the test vectors of RFC 6238, appendix B. */
	@ParameterizedTest
	@CsvSource({ "59, 287082", "1111111109, 081804", "1111111111, 050471", "1234567890, 005924", "2000000000, 279037",
			"20000000000, 353130" })
	void makesTheCodesOfTheStandard(long second, String code) {
		byte[] secret = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

		assertThat(Totp.code(secret, Totp.step(Instant.ofEpochSecond(second)))).isEqualTo(code);
	}

	/** Where the server runs must not matter: these locales write numbers in other digits. */
	@ParameterizedTest
	@ValueSource(strings = { "ar-EG", "fa-IR" })
	void writesAsciiDigitsInEveryLocale(String tag) {
		byte[] secret = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
		Locale before = Locale.getDefault();
		Locale.setDefault(Locale.forLanguageTag(tag));
		try {
			assertThat(Totp.code(secret, Totp.step(Instant.ofEpochSecond(1111111109)))).isEqualTo("081804");
			String image = QrCode.dataUri("text");
			assertThat(new String(Base64.getDecoder().decode(image.substring(image.indexOf(',') + 1)),
					StandardCharsets.UTF_8))
				.matches("\\p{ASCII}+");
		}
		finally {
			Locale.setDefault(before);
		}
	}

	/** RFC 4648, section 10, without the padding. */
	@ParameterizedTest
	@CsvSource({ "f, MY", "fo, MZXQ", "foo, MZXW6", "foob, MZXW6YQ", "fooba, MZXW6YTB", "foobar, MZXW6YTBOI" })
	void encodesInBase32(String text, String encoded) {
		assertThat(Totp.base32(text.getBytes(StandardCharsets.US_ASCII))).isEqualTo(encoded);
	}

	@Test
	void describesTheKeyToTheApp() {
		assertThat(Totp.uri("me+home@example.com", "foobar".getBytes(StandardCharsets.US_ASCII)))
			.isEqualTo("otpauth://totp/Nightjar:me%2Bhome%40example.com?secret=MZXW6YTBOI&issuer=Nightjar");
	}

}
