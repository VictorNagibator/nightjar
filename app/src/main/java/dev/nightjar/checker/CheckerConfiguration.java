package dev.nightjar.checker;

import dev.nightjar.engine.CheckEngineConfiguration;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@Import(CheckEngineConfiguration.class)
class CheckerConfiguration {

}
