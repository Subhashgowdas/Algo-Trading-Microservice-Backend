package com.algotrade.orderservice.watchlist;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.watchlist.WatchlistDtos.OrderBody;
import com.algotrade.orderservice.watchlist.WatchlistDtos.WatchlistBody;
import com.algotrade.orderservice.watchlist.WatchlistDtos.WatchlistView;
import com.algotrade.orderservice.watchlist.WatchlistDtos.Watchlists;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.Valid;

/**
 * The user's own watchlists, the same on paper and live. Needs {@code broker:read}: a watchlist only shows
 * prices, it places nothing.
 */
@RestController
@RequestMapping("/api/watchlists")
public class WatchlistController {

	private final WatchlistService watchlists;

	public WatchlistController(WatchlistService watchlists) {
		this.watchlists = watchlists;
	}

	@GetMapping
	public Watchlists all(@AuthenticationPrincipal AuthenticatedUser user) {
		return watchlists.all(user.userId());
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public WatchlistView create(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody WatchlistBody body) {
		return watchlists.create(user.userId(), body);
	}

	/** Saves the list whole: its name, its groups and their instruments in order. */
	@PutMapping("/{id}")
	public WatchlistView save(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id,
			@Valid @RequestBody WatchlistBody body) {
		return watchlists.save(user.userId(), id, body);
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		watchlists.delete(user.userId(), id);
	}

	@PutMapping("/order")
	public Watchlists reorder(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody OrderBody body) {
		return watchlists.reorder(user.userId(), body.ids());
	}
}
