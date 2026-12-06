package com.algotrade.broker_service;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

// scanBasePackages (not a separate @ComponentScan) keeps @WebMvcTest slices working.
@SpringBootApplication(scanBasePackages = {
		"com.algotrade.broker_service",
		"com.algotrade.common"
})
@ConfigurationPropertiesScan
public class BrokerServiceApplication {

	public static void main(String[] args) {
		SpringApplication.run(BrokerServiceApplication.class, args);
	}

}
