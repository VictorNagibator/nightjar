package dev.nightjar.user;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import dev.nightjar.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

/** Committed for real: concurrent logins must see each other's counts. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class LoginThrottleTests {

	@Autowired
	LoginThrottle throttle;

	@Autowired
	JdbcClient jdbc;

	@AfterEach
	void cleanUp() {
		jdbc.sql("DELETE FROM login_failures").update();
	}

	@Test
	void takesBackTheAttemptsOfLoginsThatSucceedTogether() throws Exception {
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			for (int round = 0; round < 100; round++) {
				var together = new CyclicBarrier(2);
				List<Future<?>> logins = new ArrayList<>();
				for (String email : List.of("alice@example.com", "bob@example.com")) {
					logins.add(executor.submit(() -> {
						throttle.acquire(email, request());
						together.await();
						throttle.recordSuccess(email, request());
						return null;
					}));
				}
				for (Future<?> login : logins) {
					login.get();
				}
			}
		}

		assertThat(jdbc.sql("SELECT coalesce(sum(failures), 0) FROM login_failures").query(Integer.class).single())
			.isZero();
	}

	/** Both from one address, whose count they share. */
	private static MockHttpServletRequest request() {
		var request = new MockHttpServletRequest();
		request.setRemoteAddr("203.0.113.7");
		return request;
	}

}
