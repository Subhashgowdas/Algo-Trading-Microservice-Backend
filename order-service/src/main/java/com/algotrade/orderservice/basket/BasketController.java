package com.algotrade.orderservice.basket;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.basket.BasketDtos.BasketBody;
import com.algotrade.orderservice.basket.BasketDtos.BasketView;
import com.algotrade.orderservice.basket.BasketDtos.CheckView;
import com.algotrade.orderservice.basket.BasketDtos.PlaceBody;
import com.algotrade.orderservice.basket.BasketDtos.PlaceView;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.Valid;

/**
 * Saved baskets of plans: reading needs {@code broker:read}; saving, checking and placing need
 * {@code broker:trade} (as all of /api/trading). Placing goes item by item, each a plan under every
 * rule, and stops at the first one refused or failed.
 */
@RestController
@RequestMapping("/api/trading/baskets")
@Validated
public class BasketController {

	private final BasketService baskets;

	public BasketController(BasketService baskets) {
		this.baskets = baskets;
	}

	@GetMapping
	public List<BasketView> list(@AuthenticationPrincipal AuthenticatedUser user) {
		return baskets.list(user.userId());
	}

	@GetMapping("/{id}")
	public BasketView get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		return baskets.get(user.userId(), id);
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public BasketView create(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody BasketBody body) {
		return baskets.create(user.userId(), body);
	}

	/** Saves the basket whole: its name, broker and items in order. */
	@PutMapping("/{id}")
	public BasketView update(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id,
			@Valid @RequestBody BasketBody body) {
		return baskets.update(user.userId(), id, body);
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		baskets.delete(user.userId(), id);
	}

	/** Each item as the engine would decide it now, and the margin of those it would take, together. Places nothing. */
	@PostMapping("/{id}/check")
	public CheckView check(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		return baskets.check(user.userId(), user.roles(), id);
	}

	/** Places the items in order; stops at the first refused or failed. The same key again places nothing twice. */
	@PostMapping("/{id}/place")
	public PlaceView place(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id,
			@Valid @RequestBody PlaceBody body) {
		return baskets.place(user.userId(), user.roles(), id, body.clientKey());
	}
}
