package com.algotrade.news.sources;

import java.net.URI;
import java.net.http.HttpClient;

import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import com.algotrade.news.config.NewsProperties;

/** Reads a file or an answer from the internet, whole. */
@Component
public class WebReader {

	private final RestClient rest;

	WebReader(NewsProperties properties) {
		NewsProperties.Http http = properties.http();
		JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
				.connectTimeout(http.connectTimeout()).followRedirects(HttpClient.Redirect.NEVER).build());
		requests.setReadTimeout(http.readTimeout());
		this.rest = RestClient.builder().requestFactory(requests).defaultHeader(HttpHeaders.USER_AGENT, http.userAgent()).build();
	}

	/** @throws SourceException in plain words; the address is left out, it may hold a key */
	public byte[] read(URI address) {
		try {
			// As it comes, whatever content type it claims: some feeds name one that does not exist.
			byte[] body = rest.get().uri(address).exchange((request, answer) -> {
				if (!answer.getStatusCode().is2xxSuccessful()) {
					throw refused(answer.getStatusCode().value());
				}
				return answer.getBody().readAllBytes();
			});
			if (body == null || body.length == 0) {
				throw new SourceException("Empty answer");
			}
			return body;
		} catch (ResourceAccessException e) {
			throw new SourceException("No answer");
		}
	}

	private static SourceException refused(int status) {
		return new SourceException(switch (status) {
			case 401, 403 -> "Access refused (HTTP " + status + ")";
			case 402 -> "The plan's requests for today are used up";
			case 429 -> "Too many requests";
			default -> "HTTP " + status;
		});
	}
}
