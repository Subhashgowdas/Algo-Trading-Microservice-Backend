package com.algotrade.news.sources;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.algotrade.news.NewsTest;
import com.algotrade.news.events.EventKind;
import com.algotrade.news.stories.Stories;
import com.algotrade.news.stories.Story;
import com.algotrade.news.stories.Topic;

class NewsCollectorTest extends NewsTest {

	@Autowired private Stories stories;
	@Autowired private SourceReads reads;

	@BeforeEach
	void collectOnce() {
		collector.collect();
	}

	@Test
	void keepsWhatCompaniesAnnounceWithoutTheRoutine() {
		assertThat(all(Topic.COMPANIES)).extracting(Story::title).containsExactly(
				"Neueon Corporation Limited: Agreements",
				"Infosys Ltd.: Bagging/Receiving of orders/contracts",
				"Some SME Limited: Office opened in Pune",
				"Can Fin Homes Limited: financial results, third quarter ended 30-Sep-2026");
		assertThat(all(Topic.COMPANIES)).extracting(Story::symbols)
				.containsExactly(Set.of("NEUEON"), Set.of("INFY"), Set.of(), Set.of("CANFINHOME"));
		assertThat(all(Topic.COMPANIES).get(1).summary()).isEqualTo("Infosys & partners: order won");
	}

	@Test
	void keepsTheRegulatorsHeadlinesWithoutNoticesAgainstPersons() {
		assertThat(all(Topic.ECONOMY)).extracting(Story::title)
				.containsExactly("RBI Bulletin – December 2026", "Understanding Unified Lending Interface (ULI)");
		assertThat(all(Topic.POLICY)).extracting(Story::title)
				.containsExactly("Framework for deployment of funds by Clearing Corporations");
	}

	@Test
	void fillsTheCalendar() {
		assertThat(jdbc.sql("SELECT kind || ' ' || event_date || ' ' || coalesce(symbol, '-') || ' ' || detail FROM market_events ORDER BY event_date")
				.query(String.class).list()).containsExactly(
						EventKind.BONUS + " 2026-12-24 - Bonus 2:1",
						EventKind.DIVIDEND + " 2026-12-29 CANFINHOME Interim dividend - Rs 8.50 per share",
						EventKind.SPLIT + " 2027-01-08 - Face value split (sub-division) - from Rs 5/- per share to Re 1/- per share");
	}

	@Test
	void namesTheSharesOfAMarketauxStory() {
		assertThat(all(Topic.GLOBAL)).singleElement().satisfies(s -> {
			assertThat(s.publisher()).isEqualTo("news.example.com");
			assertThat(s.symbols()).containsExactlyInAnyOrder("INFY", "IOC");
		});
		WEB.verify(getRequestedFor(urlPathEqualTo("/marketaux")).withQueryParam("api_token", equalTo("secret-key"))
				.withQueryParam("countries", equalTo("us,gb,jp,cn,de")).withQueryParam("published_after", equalTo("2026-12-25T12:10:00")));
	}

	@Test
	void readsASourceAgainOnlyWhenItIsDueAndKeepsAStoryOnce() {
		int kept = all(null).size();
		clock.add(Duration.ofMinutes(4));
		collector.collect();
		assertThat(timesRead("announcements")).isEqualTo(1);
		clock.add(Duration.ofMinutes(1));
		collector.collect();
		assertThat(timesRead("announcements")).isEqualTo(2);
		assertThat(timesRead("sebi")).isEqualTo(1);
		assertThat(timesRead("companies")).as("kept for a day, from an earlier test too").isLessThanOrEqualTo(1);
		assertThat(all(null)).hasSize(kept);
	}

	@Test
	void staysWithinAPlansRequestsAndHours() {
		clock.set("2026-12-27T07:00:00");
		for (int hour = 0; hour < 24; hour++) {
			collector.collect();
			clock.add(Duration.ofHours(1));
		}
		// one on the 26th; 16 open hours for 4 requests: at 07, 11, 15 and 19
		assertThat(timesRead("marketaux")).isEqualTo(1 + 4);
	}

	@Test
	void aSourceThatFailsStopsNoOtherAndLeavesWhatWasKept() {
		int kept = all(null).size();
		answers("announcements", 503, "");
		answers("rbi", 200, "<html>Maintenance");
		answers("marketaux", 402, "{\"error\":{\"code\":\"usage_limit_reached\"}}");
		answers("sebi", 200, file("sebi.xml").replace("Framework for", "New framework for"));
		clock.set("2026-12-27T12:00:00");
		collector.collect();

		assertThat(all(null)).hasSize(kept + 1);
		assertThat(reads.all().get("nse-announcements").error()).isEqualTo("HTTP 503");
		assertThat(reads.all().get("nse-announcements").workedAt()).isNotNull();
		assertThat(reads.all().get("rbi").error()).isEqualTo("Not a readable feed");
		assertThat(reads.all().get("marketaux").error()).isEqualTo("The plan's requests for today are used up");
		assertThat(reads.all().get("sebi").error()).isNull();

		answers("announcements", 200, file("announcements.xml"));
		clock.add(Duration.ofMinutes(5));
		collector.collect();
		assertThat(reads.all().get("nse-announcements").error()).isNull();
	}

	/** Seen on a real feed: "rss+xml", which is no content type at all. */
	@Test
	void aFeedIsReadWhateverContentTypeItClaims() {
		int kept = all(null).size();
		WEB.stubFor(get(urlPathEqualTo("/sebi")).willReturn(aResponse().withHeader("Content-Type", "rss+xml; charset=utf-8")
				.withBody(file("sebi.xml").replace("Framework for", "New framework for"))));
		clock.set("2026-12-27T12:00:00");
		collector.collect();
		assertThat(reads.all().get("sebi").error()).isNull();
		assertThat(all(null)).hasSize(kept + 1);
	}

	@Test
	void deletesWhatIsOlderThanItsTime() {
		clock.set("2027-01-24T03:30:00"); // 30 days: until 25 December 03:30
		collector.deleteOld();
		assertThat(all(null)).isNotEmpty().allSatisfy(s -> assertThat(s.publishedAt()).isAfter("2026-12-24T22:00:00Z"));
		assertThat(jdbc.sql("SELECT count(*) FROM market_events").query(Integer.class).single()).isEqualTo(2);
	}

	private List<Story> all(Topic topic) {
		return stories.list(topic, Set.of(), null, 100).stream().map(Stories.Kept::story).toList();
	}

	private static int timesRead(String path) {
		return WEB.countRequestsMatching(getRequestedFor(urlPathEqualTo("/" + path)).build()).getCount();
	}
}
