package com.algotrade.orderservice.instruments;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.instruments.InstrumentDtos.ListStatus;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchResult;
import com.algotrade.orderservice.trading.TradingService;
import com.algotrade.security.AuthenticatedUser;

/**
 * A broker's own instrument list: search it to pick what a plan trades. Reading needs
 * {@code broker:read}; loading the list again needs {@code broker:trade}. {@code broker} names the
 * account (ZERODHA; PAPER uses its price feed's list); without it, the side the user's switch is on.
 * A broker of the other side: 409 MODE_MISMATCH.
 */
@RestController
@RequestMapping("/api/instruments")
public class InstrumentController {

	private final InstrumentService instruments;
	private final TradingService trading;

	public InstrumentController(InstrumentService instruments, TradingService trading) {
		this.instruments = instruments;
		this.trading = trading;
	}

	/** E.g. {@code ?q=infy}, {@code ?q=NSE:INFY}, {@code ?q=nifty 24000 ce&exchange=NFO}. At most 50, best first. */
	@GetMapping("/search")
	public SearchResult search(@AuthenticationPrincipal AuthenticatedUser user, @RequestParam String q,
			@RequestParam(required = false) String exchange, @RequestParam(required = false) Integer limit,
			@RequestParam(required = false) String broker) {
		return instruments.search(user.userId(), trading.listBroker(broker), q, exchange, limit);
	}

	@GetMapping("/status")
	public ListStatus status(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String broker) {
		return instruments.status(user.userId(), trading.listBroker(broker));
	}

	/** Downloads the list again in the background; poll {@code /status} until {@code loading} is false. */
	@PostMapping("/refresh")
	public ListStatus refresh(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String broker) {
		return instruments.refresh(user.userId(), trading.listBroker(broker));
	}
}
