package dev.nightjar.checker;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ConnectivityTests {

	@Test
	void onlineIfAnyControlHostIsReachable() throws IOException {
		try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
				Connectivity connectivity = new Connectivity(
						List.of("127.0.0.1:" + closedPort(), "127.0.0.1:" + server.getLocalPort()))) {
			assertThat(connectivity.isOnline()).isTrue();
		}
	}

	@Test
	void offlineIfNoControlHostIsReachable() throws IOException {
		try (Connectivity connectivity = new Connectivity(List.of("127.0.0.1:" + closedPort()))) {
			assertThat(connectivity.isOnline()).isFalse();
		}
	}

	@Test
	void assumesOnlineWithoutControlHosts() {
		try (Connectivity connectivity = new Connectivity(List.of())) {
			assertThat(connectivity.isOnline()).isTrue();
		}
	}

	private static int closedPort() throws IOException {
		try (ServerSocket socket = new ServerSocket(0)) {
			return socket.getLocalPort();
		}
	}

}
