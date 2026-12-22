package com.algotrade.orderservice.instruments;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.instruments.InstrumentDtos.ListStatus;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchResult;
import com.algotrade.security.AuthenticatedUser;

/**
 * The broker's instrument list: search it to pick what a plan trades. Reading needs
 * {@code broker:read}; loading the list again needs {@code broker:trade}.
 */
@RestController
@RequestMapping("/api/instruments")
public class InstrumentController {

	private final InstrumentService instruments;

	public InstrumentController(InstrumentService instruments) {
		this.instruments = instruments;
	}

	/** E.g. {@code ?q=infy}, {@code ?q=NSE:INFY}, {@code ?q=nifty 24000 ce&exchange=NFO}. At most 50, best first. */
	@GetMapping("/search")
	public SearchResult search(@AuthenticationPrincipal AuthenticatedUser user, @RequestParam String q,
			@RequestParam(required = false) String exchange, @RequestParam(required = false) Integer limit) {
		return instruments.search(user.userId(), q, exchange, limit);
	}

	@GetMapping("/status")
	public ListStatus status(@AuthenticationPrincipal AuthenticatedUser user) {
		return instruments.status(user.userId());
	}

	/** Downloads the list again in the background; poll {@code /status} until {@code loading} is false. */
	@PostMapping("/refresh")
	public ListStatus refresh(@AuthenticationPrincipal AuthenticatedUser user) {
		return instruments.refresh(user.userId());
	}
}
