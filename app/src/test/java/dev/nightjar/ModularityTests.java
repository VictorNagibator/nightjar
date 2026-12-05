package dev.nightjar;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

import static org.assertj.core.api.Assertions.assertThat;

class ModularityTests {

	@Test
	void modulesRespectTheirBoundaries() {
		ApplicationModules modules = ApplicationModules.of(NightjarApplication.class);

		assertThat(modules).isNotEmpty();
		modules.verify();
	}

}
