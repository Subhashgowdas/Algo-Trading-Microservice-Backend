package com.algotrade.news.sources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

class RssTest {

	@Test
	void readsEntriesAsPlainText() {
		assertThat(items("""
				<rss xmlns:media="m"><channel><title>The feed</title>
				<item><media:title>Another title</media:title><title>A &amp;amp; B</title><link> https://a.example </link>
				<description><![CDATA[<p>One&nbsp;line,<br>two</p>]]></description><guid>1</guid><pubDate>now</pubDate></item>
				<item><title>Only a title</title></item></channel></rss>"""))
				.containsExactly(new Rss.Item("A & B", "https://a.example", "One line, two", "now"),
						new Rss.Item("Only a title", "", "", ""));
	}

	@Test
	void neverLoadsWhatAFeedPointsTo() {
		assertThatThrownBy(() -> items("""
				<!DOCTYPE rss [<!ENTITY secret SYSTEM "file:///c:/windows/win.ini">]>
				<rss><channel><item><title>&secret;</title></item></channel></rss>""")).isInstanceOf(SourceException.class);
	}

	@Test
	void anErrorPageIsNoFeed() {
		assertThatThrownBy(() -> items("<html><body>Down<br></body></html>")).isInstanceOf(SourceException.class);
	}

	private static List<Rss.Item> items(String feed) {
		return Rss.items(feed.getBytes(StandardCharsets.UTF_8));
	}
}
