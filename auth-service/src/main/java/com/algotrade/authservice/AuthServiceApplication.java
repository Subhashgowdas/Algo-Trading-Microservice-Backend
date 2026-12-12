package com.algotrade.authservice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

// scanBasePackages (rather than a separate @ComponentScan) keeps Spring Boot's
// test-slice filters working, e.g. @WebMvcTest.
@SpringBootApplication(scanBasePackages = {
		"com.algotrade.authservice",
		"com.algotrade.common"
})
@ConfigurationPropertiesScan
public class AuthServiceApplication {

	public static void main(String[] args) {
		SpringApplication.run(AuthServiceApplication.class, args);
	}

}
