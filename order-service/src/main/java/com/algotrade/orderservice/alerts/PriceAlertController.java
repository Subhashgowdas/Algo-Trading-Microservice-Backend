package com.algotrade.orderservice.alerts;

import java.util.List;

import jakarta.validation.Valid;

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

import com.algotrade.orderservice.alerts.PriceAlertDtos.AlertChange;
import com.algotrade.orderservice.alerts.PriceAlertDtos.NewAlert;
import com.algotrade.orderservice.alerts.PriceAlertDtos.PriceAlertView;
import com.algotrade.security.AuthenticatedUser;

/**
 * The user's own price alerts, on the side they are working on. Needs {@code broker:read} only: an alert tells its
 * trader about a price, it places nothing.
 */
@RestController
@RequestMapping("/api/trading/alerts")
public class PriceAlertController {

	private final PriceAlertService alerts;

	public PriceAlertController(PriceAlertService alerts) {
		this.alerts = alerts;
	}

	@GetMapping
	public List<PriceAlertView> all(@AuthenticationPrincipal AuthenticatedUser user) {
		return alerts.all(user.userId());
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public PriceAlertView create(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody NewAlert body) {
		return alerts.create(user.userId(), body);
	}

	@PutMapping("/{id}")
	public PriceAlertView change(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id,
			@Valid @RequestBody AlertChange body) {
		return alerts.change(user.userId(), id, body);
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		alerts.delete(user.userId(), id);
	}
}
