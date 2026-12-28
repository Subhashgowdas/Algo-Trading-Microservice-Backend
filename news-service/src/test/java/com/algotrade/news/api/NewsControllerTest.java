package com.algotrade.news.api;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.ResultActions;

import com.algotrade.news.NewsTest;
import com.algotrade.news.Tokens;
import com.jayway.jsonpath.JsonPath;

class NewsControllerTest extends NewsTest {

	@BeforeEach
	void collectOnce() {
		collector.collect();
	}

	@Test
	void givesPagesFromTheNewest() throws Exception {
		String first = ask("/api/news?limit=5").andExpect(status().isOk()).andExpect(jsonPath("$.stories", hasSize(5)))
				.andExpect(jsonPath("$.stories[0].title").value("Neueon Corporation Limited: Agreements"))
				.andExpect(jsonPath("$.stories[0].symbols", contains("NEUEON")))
				.andExpect(jsonPath("$.stories[0].publishedAt").value("2026-12-26T12:02:10Z"))
				.andReturn().getResponse().getContentAsString();
		Number next = JsonPath.read(first, "$.next");
		ask("/api/news?limit=5&before=" + next).andExpect(jsonPath("$.stories", hasSize(3))).andExpect(jsonPath("$.next", nullValue()));
	}

	@Test
	void givesOneTopicOrTheNewsOfSomeShares() throws Exception {
		ask("/api/news?topic=POLICY").andExpect(jsonPath("$.stories", hasSize(1))).andExpect(jsonPath("$.stories[0].publisher").value("SEBI"));
		ask("/api/news?symbols=INFY,CANFINHOME").andExpect(jsonPath("$.stories", hasSize(3)));
		ask("/api/news?symbols=TCS").andExpect(jsonPath("$.stories", hasSize(0)));
	}

	@Test
	void givesTheCalendarOfTheDaysAskedFor() throws Exception {
		ask("/api/news/calendar").andExpect(jsonPath("$[*].symbol", contains("CANFINHOME"))).andExpect(jsonPath("$[0].date").value("2026-12-29"));
		ask("/api/news/calendar?from=2026-12-24&until=2027-01-31").andExpect(jsonPath("$", hasSize(3)));
		ask("/api/news/calendar?from=2026-12-24&until=2027-12-24").andExpect(status().isBadRequest());
	}

	@Test
	void saysWhereNewsComesFrom() throws Exception {
		ask("/api/news/sources").andExpect(jsonPath("$", hasSize(7)))
				.andExpect(jsonPath("$[?(@.code == 'sebi')].topics[0]", contains("POLICY")))
				.andExpect(jsonPath("$[?(@.code == 'sebi')].workedAt", contains("2026-12-26T12:10:00Z")));
	}

	@Test
	void refusesWrongQuestionsAndStrangers() throws Exception {
		ask("/api/news?topic=SPORT").andExpect(status().isBadRequest());
		ask("/api/news?limit=1000").andExpect(status().isBadRequest());
		mvc.perform(get("/api/news")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/news").header(HttpHeaders.AUTHORIZATION, Tokens.bearer("profile"))).andExpect(status().isForbidden());
	}

	private ResultActions ask(String path) throws Exception {
		return mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, Tokens.bearer("broker:read")));
	}
}
