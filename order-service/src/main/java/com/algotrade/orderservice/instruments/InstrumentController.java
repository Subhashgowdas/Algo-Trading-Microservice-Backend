package com.algotrade.orderservice.instruments;

import java.util.List;
import java.util.Set;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.instruments.InstrumentDtos.GroupView;
import com.algotrade.orderservice.instruments.InstrumentDtos.ListStatus;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchResult;
import com.algotrade.orderservice.trading.BrokerSides;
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
	private final BrokerSides sides;

	public InstrumentController(InstrumentService instruments, BrokerSides sides) {
		this.instruments = instruments;
		this.sides = sides;
	}

	/**
	 * E.g. {@code ?q=infy}, {@code ?q=NSE:INFY}, {@code ?q=nifty 24000 ce&exchange=NFO}, best first, at most 250.
	 * {@code kind} (STOCK, ETF, INDEX, FUTURE, OPTION; repeatable) and {@code group} (a ready-made list, see
	 * {@link #groups}) narrow it; with one of them {@code q} may be left out.
	 */
	@GetMapping("/search")
	public SearchResult search(@AuthenticationPrincipal AuthenticatedUser user, @RequestParam(required = false) String q,
			@RequestParam(required = false) String exchange,
			@RequestParam(name = "kind", required = false) Set<InstrumentKind> kinds,
			@RequestParam(required = false) String group, @RequestParam(required = false) Integer limit,
			@RequestParam(required = false) String broker) {
		return instruments.search(user.userId(), sides.listBroker(broker), q, exchange, kinds, group, limit);
	}

	/** Ready-made lists: index members (Nifty 50, Bank Nifty...) and the stocks with futures and options. */
	@GetMapping("/groups")
	public List<GroupView> groups(@RequestParam(required = false) String broker) {
		return instruments.groups(sides.listBroker(broker));
	}

	@GetMapping("/status")
	public ListStatus status(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String broker) {
		return instruments.status(user.userId(), sides.listBroker(broker));
	}

	/** Downloads the list again in the background; poll {@code /status} until {@code loading} is false. */
	@PostMapping("/refresh")
	public ListStatus refresh(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String broker) {
		return instruments.refresh(user.userId(), sides.listBroker(broker));
	}
}
