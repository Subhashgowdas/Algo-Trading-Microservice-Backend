package com.algotrade.news.nse;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.algotrade.news.config.NewsProperties;
import com.algotrade.news.sources.SourceException;
import com.algotrade.news.sources.WebReader;

/**
 * Which NSE symbol a company has, from the exchange's list of listed companies. Feeds name companies, never
 * symbols; without the list a story could never be found under its share.
 */
@Component
public class Companies {

	/** The list has had more than 2,000 for years; a shorter one is taken as broken. */
	private static final int FEWEST = 100;

	private final NewsProperties.File settings;
	private final WebReader web;
	private Map<String, String> symbols = Map.of();
	private Instant readAt = Instant.MIN;

	Companies(NewsProperties properties, WebReader web) {
		this.settings = properties.nse().companies();
		this.web = web;
	}

	/** Reads the list when it is old. An old list is used on when the new one cannot be read. @throws SourceException when there is none at all */
	public synchronized void refresh(Instant now) {
		if (!symbols.isEmpty() && now.isBefore(readAt.plus(settings.every()))) {
			return;
		}
		try {
			symbols = parse(new String(web.read(settings.url()), StandardCharsets.UTF_8));
			readAt = now;
		} catch (SourceException e) {
			if (symbols.isEmpty()) {
				throw new SourceException("NSE's list of companies: " + e.getMessage(), e);
			}
		}
	}

	/** By name, however "Limited" and the punctuation are written. */
	public synchronized Optional<String> symbolOf(String company) {
		return Optional.ofNullable(symbols.get(key(company)));
	}

	public synchronized boolean lists(String symbol) {
		return symbols.containsValue(symbol);
	}

	/** Symbol and name are the first two columns; the file quotes nothing. */
	private static Map<String, String> parse(String csv) {
		Map<String, String> byName = new HashMap<>();
		csv.lines().skip(1).map(line -> line.split(",", 3)).filter(cells -> cells.length == 3)
				.forEach(cells -> byName.put(key(cells[1]), cells[0].strip()));
		if (byName.size() < FEWEST) {
			throw new SourceException("only " + byName.size() + " companies");
		}
		return byName;
	}

	private static String key(String company) {
		return company.toLowerCase(Locale.ROOT).replaceAll("\\b(limited|ltd|the)\\b", "").replaceAll("[^a-z0-9]", "");
	}
}
