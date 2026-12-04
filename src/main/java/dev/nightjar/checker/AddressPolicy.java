package dev.nightjar.checker;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.List;

/**
 * Decides which addresses checks may connect to, so that a monitor cannot reach our own
 * network: private ranges, loopback, cloud metadata services and the like.
 *
 * <p>IPv4 addresses are refused if they belong to a special-purpose block that is not
 * globally reachable (RFC 6890). IPv6 addresses are refused unless they are global
 * unicast ({@code 2000::/3}), which also refuses IPv4-mapped and NAT64 forms of private
 * addresses, and tunnelling ranges that embed an IPv4 address.
 */
final class AddressPolicy {

	private static final List<Cidr> FORBIDDEN_IPV4 = Cidr.parseAll(List.of(
			"0.0.0.0/8", // "this network"
			"10.0.0.0/8", // private
			"100.64.0.0/10", // carrier-grade NAT
			"127.0.0.0/8", // loopback
			"169.254.0.0/16", // link-local, including cloud metadata at 169.254.169.254
			"172.16.0.0/12", // private
			"192.0.0.0/24", // IETF protocol assignments
			"192.0.2.0/24", // documentation
			"192.88.99.0/24", // 6to4 relay anycast
			"192.168.0.0/16", // private
			"198.18.0.0/15", // benchmarking
			"198.51.100.0/24", // documentation
			"203.0.113.0/24", // documentation
			"224.0.0.0/4", // multicast
			"240.0.0.0/4")); // reserved, including broadcast

	private static final Cidr GLOBAL_UNICAST_IPV6 = Cidr.parse("2000::/3");

	private static final List<Cidr> FORBIDDEN_IPV6 = Cidr.parseAll(List.of(
			"2001::/23", // IETF protocol assignments, including Teredo
			"2001:db8::/32", // documentation
			"2002::/16", // 6to4, which embeds an IPv4 address
			"3fff::/20")); // documentation

	private final List<Cidr> allowed;

	/** @param allowedNetworks exceptions in CIDR notation, permitted even if private */
	AddressPolicy(List<String> allowedNetworks) {
		this.allowed = Cidr.parseAll(allowedNetworks);
	}

	boolean permits(InetAddress address) {
		if (allowed.stream().anyMatch((network) -> network.contains(address))) {
			return true;
		}
		return switch (address) {
			case Inet4Address ipv4 -> FORBIDDEN_IPV4.stream().noneMatch((network) -> network.contains(ipv4));
			case Inet6Address ipv6 -> GLOBAL_UNICAST_IPV6.contains(ipv6)
					&& FORBIDDEN_IPV6.stream().noneMatch((network) -> network.contains(ipv6));
			default -> false;
		};
	}

}
