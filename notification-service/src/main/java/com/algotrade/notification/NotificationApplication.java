package com.algotrade.notification;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Emails about trading: each trader's daily and weekly audit, and alerts on their GTTs. It asks
 * order-service what happened and auth-service where to write; nothing waits for it, and while it is
 * down nothing is lost: it continues where it stopped.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class NotificationApplication {

	public static void main(String[] args) {
		SpringApplication.run(NotificationApplication.class, args);
	}
}
