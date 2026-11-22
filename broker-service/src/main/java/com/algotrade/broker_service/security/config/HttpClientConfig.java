package com.algotrade.broker_service.security.config;

import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class HttpClientConfig {

	@Bean
	public RestClient brokerRestClient() {
		// 1. TCP-level tuning for low latency
		SocketConfig socketConfig = SocketConfig.custom()
				.setTcpNoDelay(true)
				.setSoTimeout(Timeout.ofSeconds(3))
				.build();

		// 2. Connection pool to prevent socket starvation
		PoolingHttpClientConnectionManager connectionManager =
				new PoolingHttpClientConnectionManager();
		connectionManager.setDefaultSocketConfig(socketConfig);
		connectionManager.setMaxTotal(300);
		connectionManager.setDefaultMaxPerRoute(150);

		// 3. Strict timeouts so threads never block indefinitely
		RequestConfig requestConfig = RequestConfig.custom()
				.setConnectionRequestTimeout(Timeout.ofMilliseconds(500))
				.setResponseTimeout(Timeout.ofSeconds(5))
				.build();

		// 4. Assemble the Apache HttpClient
		CloseableHttpClient httpClient = HttpClients.custom()
				.setConnectionManager(connectionManager)
				.setDefaultRequestConfig(requestConfig)
				.setKeepAliveStrategy((response, context) -> TimeValue.ofSeconds(30))
				.build();

		// 5. Wrap in Spring's RestClient
		HttpComponentsClientHttpRequestFactory factory =
				new HttpComponentsClientHttpRequestFactory(httpClient);

		return RestClient.builder()
				.requestFactory(factory)
				.build();
	}
}
