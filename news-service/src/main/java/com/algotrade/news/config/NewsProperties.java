package com.algotrade.news.config;

import java.net.URI;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import com.algotrade.news.stories.Topic;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

/** {@code app.*}; what each value means is said in application.yaml. */
@Validated
@ConfigurationProperties("app")
public record NewsProperties(@NotNull ZoneId zone, @NotNull Duration checkEvery, @NotNull Duration keepFor, boolean personalUse,
		@NotNull @Valid Http http, @DefaultValue List<@Valid Feed> feeds, @NotNull @Valid Nse nse,
		@NotNull @Valid Marketaux marketaux) {

	public record Http(@NotNull Duration connectTimeout, @NotNull Duration readTimeout, @NotBlank String userAgent) {}

	/**
	 * A plain RSS feed.
	 *
	 * @param skipLinks  stories whose link has one of these in it are left out
	 * @param skipTitles stories whose title starts with one of these are left out
	 * @param personalUseOnly its publisher gives it free for personal, non-commercial use only: read while
	 *                        {@code app.personal-use} is on
	 */
	public record Feed(@NotBlank String code, @NotBlank String publisher, @NotNull Topic topic, @NotNull URI url,
			@NotNull Duration every, @DefaultValue List<String> skipLinks, @DefaultValue List<String> skipTitles,
			@DefaultValue("false") boolean personalUseOnly) {}

	/** The feeds this installation may read. */
	public List<Feed> feedsInUse() {
		return feeds.stream().filter(feed -> personalUse || !feed.personalUseOnly()).toList();
	}

	public record Nse(@NotBlank String publisher, @NotNull @Valid File announcements, @NotNull @Valid File results,
			@NotNull @Valid File corporateActions, @NotNull @Valid File boardMeetings, @NotNull @Valid File companies,
			@DefaultValue List<String> skipSubjects) {}

	public record File(@NotNull URI url, @NotNull Duration every) {}

	/** @param token empty: Marketaux is not read */
	public record Marketaux(String token, @NotBlank String publisher, @NotNull URI url, @Min(1) int perDay,
			@NotNull LocalTime from, @NotNull LocalTime until, @NotNull Duration lookBack, @NotEmpty List<@Valid Query> queries) {}

	public record Query(@NotNull Topic topic, @NotEmpty Map<String, String> parameters) {}
}
