package com.algotrade.news.stories;

import java.time.Instant;
import java.util.Set;

/**
 * A headline and where to read it.
 *
 * @param source  the code of the source it came from
 * @param summary a line or two in plain text; null when the source gives none
 * @param symbols the NSE symbols it is about, as they trade
 */
public record Story(String source, String publisher, Topic topic, String title, String summary, String url,
		Set<String> symbols, Instant publishedAt) {}
