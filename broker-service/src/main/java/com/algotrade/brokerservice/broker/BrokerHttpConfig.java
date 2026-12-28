package com.algotrade.brokerservice.broker;

import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * The HTTP client of every broker login: a few calls a day, so one plain client with timeouts. It
 * never retries a call: a token exchange spends the one-time request token.
 */
@Configuration(proxyBeanMethods = false)
public class BrokerHttpConfig {

	@Bean
	RestClient brokerRestClient(@Value("${app.http.broker.connect-timeout:1500ms}") Duration connectTimeout,
			@Value("${app.http.broker.read-timeout:5s}") Duration readTimeout) {
		HttpClient http = HttpClient.newBuilder()
				.version(HttpClient.Version.HTTP_1_1)
				.connectTimeout(connectTimeout)
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(readTimeout);
		return RestClient.builder().requestFactory(factory).build();
	}
}
