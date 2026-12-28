package com.algotrade.orderservice.trading;

import java.util.List;

import jakarta.validation.Valid;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.trading.StrategyDtos.ExitsBody;
import com.algotrade.orderservice.trading.StrategyDtos.StrategyBody;
import com.algotrade.orderservice.trading.StrategyDtos.StrategyCheck;
import com.algotrade.orderservice.trading.StrategyDtos.StrategyList;
import com.algotrade.orderservice.trading.StrategyDtos.StrategyPlaced;
import com.algotrade.orderservice.trading.StrategyDtos.StrategyView;
import com.algotrade.security.AuthenticatedUser;

/**
 * Option strategies: several options on one underlying, placed, watched and closed as one. Reading needs
 * {@code broker:read}; checking, placing, changing and closing need {@code broker:trade} (as all of /api/trading).
 * <p>
 * Placing answers 200 either way: with the strategy when it was taken, or with none and the failed checks when not.
 */
@RestController
@RequestMapping("/api/trading/strategies")
public class StrategyController {

	private final StrategyService strategies;

	public StrategyController(StrategyService strategies) {
		this.strategies = strategies;
	}

	/** What the engine would decide now; places nothing. */
	@PostMapping("/check")
	public StrategyCheck check(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody StrategyBody body) {
		return strategies.check(user.userId(), user.roles(), body);
	}

	/** Places every leg, the bought ones first; if one does not fill in time, what had filled is closed again. */
	@PostMapping
	public StrategyPlaced place(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody StrategyBody body) {
		return strategies.place(user.userId(), user.roles(), body);
	}

	@GetMapping
	public List<StrategyView> list(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(defaultValue = "OPEN") StrategyList view) {
		return strategies.list(user.userId(), view);
	}

	@GetMapping("/{id}")
	public StrategyView get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		return strategies.get(user.userId(), id);
	}

	/** Its stop-loss and target, watched on the combined profit of all legs. */
	@PutMapping("/{id}/exits")
	public StrategyView change(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id,
			@Valid @RequestBody ExitsBody body) {
		return strategies.change(user.userId(), id, body);
	}

	/** Closes every leg at market: the sold ones first, then those that covered them. */
	@PostMapping("/{id}/exit")
	public StrategyView exit(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		return strategies.exit(user.userId(), id);
	}
}
