package dev.nightjar.checker;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;

/** A block of addresses such as {@code 10.0.0.0/8} or {@code fc00::/7}. */
final class Cidr {

	private final byte[] network;

	private final int prefixLength;

	private Cidr(byte[] network, int prefixLength) {
		this.network = network;
		this.prefixLength = prefixLength;
	}

	static Cidr parse(String cidr) {
		int slash = cidr.indexOf('/');
		if (slash < 0) {
			throw new IllegalArgumentException("Expected address/prefix, but was " + cidr);
		}
		String address = cidr.substring(0, slash);
		// Only literals: a name here would trigger a DNS lookup.
		if (!address.contains(":") && !address.matches("[0-9.]+")) {
			throw new IllegalArgumentException("Expected an IP address, but was " + address);
		}
		byte[] network;
		try {
			network = InetAddress.getByName(address).getAddress();
		}
		catch (UnknownHostException ex) {
			throw new IllegalArgumentException("Invalid address in " + cidr, ex);
		}
		int prefixLength = Integer.parseInt(cidr.substring(slash + 1));
		if (prefixLength < 0 || prefixLength > network.length * 8) {
			throw new IllegalArgumentException("Invalid prefix length in " + cidr);
		}
		return new Cidr(network, prefixLength);
	}

	static List<Cidr> parseAll(List<String> cidrs) {
		return cidrs.stream().map(Cidr::parse).toList();
	}

	/** An IPv4 block never contains an IPv6 address, nor the reverse. */
	boolean contains(InetAddress address) {
		byte[] bytes = address.getAddress();
		if (bytes.length != network.length) {
			return false;
		}
		int fullBytes = prefixLength / 8;
		if (!Arrays.equals(bytes, 0, fullBytes, network, 0, fullBytes)) {
			return false;
		}
		int remainingBits = prefixLength % 8;
		if (remainingBits == 0) {
			return true;
		}
		int mask = 0xFF << (8 - remainingBits);
		return (bytes[fullBytes] & mask) == (network[fullBytes] & mask);
	}

	@Override
	public String toString() {
		try {
			return InetAddress.getByAddress(network).getHostAddress() + "/" + prefixLength;
		}
		catch (UnknownHostException ex) {
			throw new IllegalStateException(ex);
		}
	}

}
