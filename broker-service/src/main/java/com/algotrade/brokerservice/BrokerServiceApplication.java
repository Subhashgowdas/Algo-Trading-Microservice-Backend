package com.algotrade.brokerservice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

// scanBasePackages (not a separate @ComponentScan) keeps @WebMvcTest slices working.
@SpringBootApplication(scanBasePackages = {
		"com.algotrade.brokerservice",
		"com.algotrade.common"
})
@ConfigurationPropertiesScan
public class BrokerServiceApplication {

	public static void main(String[] args) {
		SpringApplication.run(BrokerServiceApplication.class, args);
	}

}
