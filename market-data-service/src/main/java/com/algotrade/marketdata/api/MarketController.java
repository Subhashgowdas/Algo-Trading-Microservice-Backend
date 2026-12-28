package com.algotrade.marketdata.api;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.marketdata.feed.BrokerFeeds;
import com.algotrade.marketdata.market.MarketScan;
import com.algotrade.marketdata.market.ParticipantPositions;
import com.algotrade.marketdata.market.Participants;
import com.algotrade.security.AuthenticatedUser;

/** The market as a whole: the shares of an index side by side, and who holds the open derivative positions. */
@RestController
@RequestMapping("/api/market-data")
public class MarketController {

	private final BrokerFeeds feeds;
	private final ParticipantPositions participants;

	MarketController(BrokerFeeds feeds, ParticipantPositions participants) {
		this.feeds = feeds;
		this.participants = participants;
	}

	/** {@code group}: the code of a ready-made list, such as NIFTY_50; left out: the one of the settings. */
	@GetMapping("/market-scan")
	public MarketScan.View scan(@AuthenticationPrincipal AuthenticatedUser user, @RequestParam(required = false) String group,
			@RequestParam(required = false) String broker) {
		return feeds.of(broker, user.userId()).marketScan().view(user.userId(), group);
	}

	/** The last two trading days published, the newest first. */
	@GetMapping("/participants")
	public List<Participants> participants() {
		return participants.latest();
	}
}
