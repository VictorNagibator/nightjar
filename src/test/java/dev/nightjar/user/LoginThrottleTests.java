package dev.nightjar.user;

import org.junit.jupiter.api.Test;

import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class LoginThrottleTests {

	@Test
	void countsIpv4AddressesOneByOne() {
		assertThat(network("203.0.113.7")).isEqualTo("203.0.113.7").isNotEqualTo(network("203.0.113.8"));
	}

	@Test
	void countsIpv6ByTheirSlash64() {
		assertThat(network("2001:db8:1:2::1")).isEqualTo(network("2001:db8:1:2:ffff:ffff:ffff:ffff"))
			.isNotEqualTo(network("2001:db8:1:3::1"));
	}

	private static String network(String remoteAddress) {
		var request = new MockHttpServletRequest();
		request.setRemoteAddr(remoteAddress);
		return LoginThrottle.clientNetwork(request);
	}

}
