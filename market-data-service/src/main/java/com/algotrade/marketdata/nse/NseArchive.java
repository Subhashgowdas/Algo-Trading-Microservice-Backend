package com.algotrade.marketdata.nse;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Optional;

import com.algotrade.marketdata.config.MarketDataProperties;

/** NSE's public files (nsearchives.nseindia.com), read by their path. */
public class NseArchive {

	private final MarketDataProperties.Reference settings;
	private final HttpClient http;

	public NseArchive(MarketDataProperties.Reference settings) {
		this.settings = settings;
		this.http = HttpClient.newBuilder().connectTimeout(settings.timeout())
				.followRedirects(HttpClient.Redirect.NEVER).build();
	}

	/** @throws IllegalStateException when it is not there or does not answer */
	String read(String path) {
		return find(path).orElseThrow(() -> new IllegalStateException(address(path) + " answered HTTP 404"));
	}

	/** Empty: there is no such file. @throws IllegalStateException when the archive does not answer */
	Optional<String> find(String path) {
		URI uri = address(path);
		HttpRequest request = HttpRequest.newBuilder(uri).timeout(settings.timeout())
				.header("User-Agent", settings.userAgent()).header("Accept", "text/csv").GET().build();
		try {
			HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() == 404) {
				return Optional.empty();
			}
			if (response.statusCode() != 200) {
				throw new IllegalStateException(uri + " answered HTTP " + response.statusCode());
			}
			return Optional.of(response.body());
		} catch (IOException e) {
			throw new IllegalStateException(uri + " did not answer", e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("stopped while reading " + uri, e);
		}
	}

	private URI address(String path) {
		return URI.create(settings.baseUrl() + "/" + path);
	}
}
