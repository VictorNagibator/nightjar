package dev.nightjar;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("dev")
class NightjarApplicationTests {

	@Autowired
	JdbcClient jdbc;

	@Test
	void startsAndAppliesMigrations() {
		var tables = jdbc.sql("""
				SELECT table_name FROM information_schema.tables
				WHERE table_schema = 'public'
				""").query(String.class).list();

		assertThat(tables).contains("users", "monitors", "check_results");
	}

}
