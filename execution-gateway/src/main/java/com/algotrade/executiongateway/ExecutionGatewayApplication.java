package com.algotrade.executiongateway;

import java.time.Clock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import com.algotrade.security.brokersession.BrokerServiceProperties;

/** Makes broker calls from the whitelisted static IP. Stateless: no database, restarts in seconds. */
@SpringBootApplication
@EnableConfigurationProperties({ GatewayProperties.class, BrokerServiceProperties.class })
public class ExecutionGatewayApplication {

	public static void main(String[] args) {
		SpringApplication.run(ExecutionGatewayApplication.class, args);
	}

	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}
}
