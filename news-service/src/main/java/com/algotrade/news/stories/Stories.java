package com.algotrade.news.stories;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.algotrade.news.config.Times;

/** The stories kept, in the {@code stories} table. */
@Repository
public class Stories {

	private static final int TITLE = 500;
	private static final int SUMMARY = 600;

	/** A story with its place in the list. */
	public record Kept(long id, Story story) {}

	private final JdbcClient jdbc;
	private final Clock clock;

	Stories(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/** Keeps the stories not seen before. @return how many were new */
	public int add(Collection<Story> stories) {
		Map<String, Story> byFingerprint = new LinkedHashMap<>();
		stories.forEach(s -> byFingerprint.put(Fingerprint.of(s.source(), s.url(), s.title(), s.summary()), s));
		if (byFingerprint.isEmpty()) {
			return 0;
		}
		byFingerprint.keySet().removeAll(jdbc.sql("SELECT fingerprint FROM stories WHERE fingerprint IN (:all)")
				.param("all", byFingerprint.keySet()).query(String.class).list());
		int added = 0;
		for (Map.Entry<String, Story> entry : byFingerprint.entrySet()) {
			added += insert(entry.getKey(), entry.getValue());
		}
		return added;
	}

	/**
	 * The newest first.
	 *
	 * @param topic   null: any
	 * @param symbols stories about one of these; empty: any story
	 * @param before  the id of the last story of the page before; null: the first page
	 */
	public List<Kept> list(Topic topic, Set<String> symbols, Long before, int limit) {
		StringBuilder where = new StringBuilder("TRUE");
		if (topic != null) {
			where.append(" AND topic = :topic");
		}
		if (!symbols.isEmpty()) {
			where.append(" AND symbols && string_to_array(:symbols, ',')");
		}
		if (before != null) {
			where.append(" AND (published_at, id) < (SELECT published_at, id FROM stories WHERE id = :before)");
		}
		return jdbc.sql("SELECT * FROM stories WHERE " + where + " ORDER BY published_at DESC, id DESC LIMIT :limit")
				.param("topic", topic == null ? null : topic.name()).param("symbols", String.join(",", symbols))
				.param("before", before).param("limit", limit).query(Stories::row).list();
	}

	public int deleteBefore(Instant time) {
		return jdbc.sql("DELETE FROM stories WHERE published_at < :time").param("time", Times.db(time)).update();
	}

	private int insert(String fingerprint, Story story) {
		Instant now = clock.instant();
		return jdbc.sql("""
				INSERT INTO stories (fingerprint, source, publisher, topic, title, summary, url, symbols, published_at, read_at)
				VALUES (:fingerprint, :source, :publisher, :topic, :title, :summary, :url,
				        string_to_array(:symbols, ','), :published, :now)
				ON CONFLICT (fingerprint) DO NOTHING
				""").param("fingerprint", fingerprint).param("source", story.source()).param("publisher", story.publisher())
				.param("topic", story.topic().name()).param("title", cut(story.title(), TITLE))
				.param("summary", cut(story.summary(), SUMMARY)).param("url", story.url())
				.param("symbols", String.join(",", story.symbols()))
				// A feed's clock may run ahead: nothing is newer than now, or it would stay on top
				.param("published", Times.db(story.publishedAt().isAfter(now) ? now : story.publishedAt()))
				.param("now", Times.db(now)).update();
	}

	private static String cut(String text, int most) {
		return text == null || text.length() <= most ? text : text.substring(0, most - 1).stripTrailing() + "…";
	}

	private static Kept row(ResultSet rs, int row) throws SQLException {
		return new Kept(rs.getLong("id"), new Story(rs.getString("source"), rs.getString("publisher"),
				Topic.valueOf(rs.getString("topic")), rs.getString("title"), rs.getString("summary"), rs.getString("url"),
				Set.of((String[]) rs.getArray("symbols").getArray()), Times.read(rs, "published_at")));
	}
}
