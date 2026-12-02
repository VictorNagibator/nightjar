package dev.nightjar;

import org.springframework.boot.SpringApplication;

public class TestNightjarApplication {

	public static void main(String[] args) {
		SpringApplication.from(NightjarApplication::main).with(TestcontainersConfiguration.class).withAdditionalProfiles("dev").run(args);
	}

}
