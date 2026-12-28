package com.algotrade.news.marketaux;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.web.util.UriComponentsBuilder;

import com.algotrade.news.config.NewsProperties;
import com.algotrade.news.config.NewsProperties.Marketaux;
import com.algotrade.news.config.NewsProperties.Query;
import com.algotrade.news.nse.Companies;
import com.algotrade.news.sources.NewsSource;
import com.algotrade.news.sources.Reading;
import com.algotrade.news.sources.SourceException;
import com.algotrade.news.sources.WebReader;
import com.algotrade.news.stories.Story;
import com.algotrade.news.stories.Topic;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Business and world news of Marketaux (api.marketaux.com). Its plans count requests, so the day's requests are
 * spread over the hours it is read in, each asking the next query of the settings.
 */
public class MarketauxSource implements NewsSource {

	private static final DateTimeFormatter SINCE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
	private static final String INDIA = "in";

	record Answer(List<Article> data) {}

	record Article(String title, String description, String url, String source, Instant published_at, List<Entity> entities) {}

	/** Something the story is about; a share has its symbol as Yahoo writes it, INFY.NS. */
	record Entity(String symbol, String name, String country) {}

	private final Marketaux settings;
	private final WebReader web;
	private final Companies companies;
	private final JsonMapper json;

	MarketauxSource(NewsProperties properties, WebReader web, Companies companies, JsonMapper json) {
		this.settings = properties.marketaux();
		this.web = web;
		this.companies = companies;
		this.json = json;
	}

	@Override
	public String code() {
		return "marketaux";
	}

	@Override
	public String publisher() {
		return settings.publisher();
	}

	@Override
	public Set<Topic> topics() {
		return settings.queries().stream().map(Query::topic).collect(Collectors.toUnmodifiableSet());
	}

	@Override
	public Pace pace() {
		Duration open = Duration.between(settings.from(), settings.until());
		return new Pace(open.dividedBy(settings.perDay()), settings.perDay(), settings.from(), settings.until());
	}

	@Override
	public Reading read(Instant now) {
		companies.refresh(now);
		Query query = queryAt(now);
		return Reading.ofStories(articles(query, now).stream()
				.filter(a -> a.title() != null && a.url() != null && a.url().startsWith("http") && a.published_at() != null)
				.map(a -> new Story(code(), Optional.ofNullable(a.source()).orElse(publisher()), query.topic(), a.title().strip(),
						a.description() == null || a.description().isBlank() ? null : a.description().strip(), a.url(), symbols(a),
						a.published_at()))
				.toList());
	}

	/** In turn by the time, not by a count: a restart does not begin with the first one again. */
	private Query queryAt(Instant now) {
		long turn = now.toEpochMilli() / pace().every().toMillis();
		return settings.queries().get((int) (turn % settings.queries().size()));
	}

	private List<Article> articles(Query query, Instant now) {
		UriComponentsBuilder address = UriComponentsBuilder.fromUri(settings.url());
		query.parameters().forEach((name, value) -> address.queryParam(name, "{" + name + "}"));
		address.queryParam("published_after", SINCE.format(LocalDateTime.ofInstant(now.minus(settings.lookBack()), ZoneOffset.UTC)))
				.queryParam("api_token", "{api_token}");
		URI uri = address.encode().buildAndExpand(values(query)).toUri();
		try {
			Answer answer = json.readValue(web.read(uri), Answer.class);
			if (answer.data() == null) {
				throw new SourceException("Not the answer expected");
			}
			return answer.data();
		} catch (JacksonException e) {
			throw new SourceException("Not the answer expected");
		}
	}

	private Map<String, String> values(Query query) {
		Map<String, String> values = new HashMap<>(query.parameters());
		values.put("api_token", settings.token());
		return values;
	}

	/** The Indian shares among what it is about, as NSE writes them. */
	private Set<String> symbols(Article article) {
		return article.entities() == null ? Set.of() : article.entities().stream()
				.filter(e -> INDIA.equalsIgnoreCase(e.country()) && e.symbol() != null)
				.map(this::nseSymbol).filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
	}

	private String nseSymbol(Entity entity) {
		String symbol = entity.symbol().split("\\.")[0];
		return companies.lists(symbol) ? symbol : entity.name() == null ? null : companies.symbolOf(entity.name()).orElse(null);
	}
}
