package com.algotrade.orderservice.watchlist;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.watchlist.WatchlistDtos.AddBody;
import com.algotrade.orderservice.watchlist.WatchlistDtos.OrderBody;
import com.algotrade.orderservice.watchlist.WatchlistDtos.Watchlists;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.Valid;

/**
 * The user's own five watchlists. Each call answers with all of them. Needs {@code broker:read}:
 * a watchlist only shows prices, it places nothing.
 */
@RestController
@RequestMapping("/api/watchlists")
public class WatchlistController {

	private final WatchlistService watchlists;

	public WatchlistController(WatchlistService watchlists) {
		this.watchlists = watchlists;
	}

	@GetMapping
	public Watchlists lists(@AuthenticationPrincipal AuthenticatedUser user) {
		return watchlists.lists(user.userId());
	}

	@PostMapping("/{list}/items")
	public Watchlists add(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable int list,
			@Valid @RequestBody AddBody body) {
		return watchlists.add(user.userId(), list, body.instrument());
	}

	/** {@code ?instrument=NSE:INFY} (a query parameter: index names have spaces). */
	@DeleteMapping("/{list}/items")
	public Watchlists remove(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable int list,
			@RequestParam String instrument) {
		return watchlists.remove(user.userId(), list, instrument);
	}

	@PutMapping("/{list}/order")
	public Watchlists reorder(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable int list,
			@Valid @RequestBody OrderBody body) {
		return watchlists.reorder(user.userId(), list, body.instruments());
	}
}
