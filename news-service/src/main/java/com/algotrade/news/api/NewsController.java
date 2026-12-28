package com.algotrade.news.api;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.algotrade.news.events.EventKind;
import com.algotrade.news.events.MarketEvent;
import com.algotrade.news.events.MarketEvents;
import com.algotrade.news.sources.NewsSources;
import com.algotrade.news.sources.SourceReads;
import com.algotrade.news.sources.SourceReads.LastRead;
import com.algotrade.news.stories.Stories;
import com.algotrade.news.stories.Story;
import com.algotrade.news.stories.Topic;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

/** News, the calendar and how fresh both are; the same for every user. */
@RestController
@RequestMapping("/api/news")
public class NewsController {

	/** The longest stretch of the calendar asked for at once. */
	private static final int MOST_DAYS = 100;

	public record StoryView(long id, Topic topic, String title, String summary, String url, String publisher,
			Collection<String> symbols, Instant publishedAt) {

		static StoryView of(Stories.Kept kept) {
			Story story = kept.story();
			return new StoryView(kept.id(), story.topic(), story.title(), story.summary(), story.url(), story.publisher(),
					new TreeSet<>(story.symbols()), story.publishedAt());
		}
	}

	/** @param next give it as {@code before} for the page after this one; null: there is none */
	public record StoryPage(List<StoryView> stories, Long next) {}

	public record EventView(LocalDate date, EventKind kind, String company, String symbol, String detail) {

		static EventView of(MarketEvent event) {
			return new EventView(event.date(), event.kind(), event.company(), event.symbol(), event.detail());
		}
	}

	/** @param workedAt the last reading that worked; null: none yet. @param error why the last one failed; null: it worked */
	public record SourceView(String code, String publisher, Set<Topic> topics, Instant workedAt, String error) {}

	private final Stories stories;
	private final MarketEvents events;
	private final NewsSources sources;
	private final SourceReads reads;
	private final Clock clock;

	NewsController(Stories stories, MarketEvents events, NewsSources sources, SourceReads reads, Clock clock) {
		this.stories = stories;
		this.events = events;
		this.sources = sources;
		this.reads = reads;
		this.clock = clock;
	}

	/** The newest first; {@code symbols}: only stories about one of these shares (NSE symbols, such as INFY). */
	@GetMapping
	public StoryPage stories(@RequestParam(required = false) Topic topic,
			@RequestParam(defaultValue = "") @Size(max = 250) Set<@Size(max = 40) String> symbols,
			@RequestParam(required = false) Long before, @RequestParam(defaultValue = "30") @Min(1) @Max(100) int limit) {
		List<Stories.Kept> found = stories.list(topic, symbols, before, limit + 1);
		List<StoryView> page = found.stream().limit(limit).map(StoryView::of).toList();
		return new StoryPage(page, found.size() > limit ? page.getLast().id() : null);
	}

	/** What happens on these days, both included; without days, the next seven. */
	@GetMapping("/calendar")
	public List<EventView> calendar(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate until) {
		LocalDate first = from == null ? LocalDate.now(clock) : from;
		LocalDate last = until == null ? first.plusDays(6) : until;
		if (last.isBefore(first) || last.isAfter(first.plusDays(MOST_DAYS))) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ask for 1 to " + MOST_DAYS + " days");
		}
		return events.between(first, last).stream().map(EventView::of).toList();
	}

	/** Where the news comes from, which topics each source fills and when it was last read. */
	@GetMapping("/sources")
	public List<SourceView> sources() {
		Map<String, LastRead> last = reads.all();
		return sources.all().stream().map(s -> {
			LastRead read = last.get(s.code());
			return new SourceView(s.code(), s.publisher(), s.topics(), read == null ? null : read.workedAt(),
					read == null ? null : read.error());
		}).toList();
	}
}
