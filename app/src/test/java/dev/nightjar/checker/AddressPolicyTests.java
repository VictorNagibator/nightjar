package dev.nightjar.checker;

import java.net.InetAddress;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class AddressPolicyTests {

	private final AddressPolicy policy = new AddressPolicy(List.of());

	@ParameterizedTest
	@ValueSource(strings = { "0.0.0.0", "10.1.2.3", "100.64.0.1", "127.0.0.1", "127.255.255.254", "169.254.169.254",
			"172.16.0.1", "172.31.255.255", "192.0.0.170", "192.0.2.1", "192.168.1.1", "198.18.0.1", "198.51.100.1",
			"203.0.113.1", "224.0.0.1", "240.0.0.1", "255.255.255.255",
			// IPv6: loopback, unspecified, unique local, link-local, multicast
			"::1", "::", "fd12:3456::1", "fe80::1", "ff02::1",
			// IPv4 in IPv6 disguises: compatible, NAT64, 6to4, Teredo
			"::7f00:1", "64:ff9b::a9fe:a9fe", "2002:a00:1::1", "2001:0:4136:e378:8000:63bf:3fff:fdd2",
			"2001:db8::1", "3fff::1" })
	void refusesNonPublicAddresses(String address) throws Exception {
		assertThat(policy.permits(InetAddress.getByName(address))).isFalse();
	}

	@ParameterizedTest
	@ValueSource(strings = { "1.1.1.1", "8.8.8.8", "172.15.255.255", "172.32.0.1", "100.128.0.1", "93.184.215.14",
			"2606:4700:4700::1111", "2a00:1450:4001::200e" })
	void permitsPublicAddresses(String address) throws Exception {
		assertThat(policy.permits(InetAddress.getByName(address))).isTrue();
	}

	/** Java turns an IPv4-mapped IPv6 literal into the IPv4 address itself. */
	@Test
	void refusesIpv4MappedPrivateAddress() throws Exception {
		assertThat(policy.permits(InetAddress.getByName("::ffff:10.0.0.1"))).isFalse();
	}

	@Test
	void permitsExplicitlyAllowedNetworks() throws Exception {
		var intranet = new AddressPolicy(List.of("10.1.0.0/16", "fd00::/8"));

		assertThat(intranet.permits(InetAddress.getByName("10.1.2.3"))).isTrue();
		assertThat(intranet.permits(InetAddress.getByName("fd00::1"))).isTrue();
		assertThat(intranet.permits(InetAddress.getByName("10.2.0.1"))).isFalse();
		assertThat(intranet.permits(InetAddress.getByName("127.0.0.1"))).isFalse();
	}

	@ParameterizedTest
	@ValueSource(strings = { "10.0.0.0", "localhost/8", "10.0.0.0/33", "::/129", "10.0.0.0/x" })
	void rejectsInvalidNetworks(String cidr) {
		assertThatIllegalArgumentException().isThrownBy(() -> new AddressPolicy(List.of(cidr)));
	}

}
