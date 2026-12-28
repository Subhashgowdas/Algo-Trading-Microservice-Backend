package com.algotrade.orderservice.mode;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/**
 * The user's paper/live switch. Every trading screen and request then works on that side only
 * (see {@link ModeFilter}). Switching never touches running trades: live stops, GTTs and intraday
 * exits go on while the user is on paper, and the reverse.
 */
@RestController
@RequestMapping("/api/trading/mode")
public class TradingModeController {

	public record ModeView(TradingMode mode) {}

	public record ModeBody(@NotNull TradingMode mode) {}

	private final TraderModeService modes;

	public TradingModeController(TraderModeService modes) {
		this.modes = modes;
	}

	@GetMapping
	public ModeView mode(@AuthenticationPrincipal AuthenticatedUser user) {
		return new ModeView(modes.current(user.userId()));
	}

	@PutMapping
	public ModeView switchTo(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody ModeBody body) {
		return new ModeView(modes.switchTo(user.userId(), body.mode()));
	}
}
