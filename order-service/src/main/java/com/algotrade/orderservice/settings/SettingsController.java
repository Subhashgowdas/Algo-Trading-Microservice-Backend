package com.algotrade.orderservice.settings;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TraderModeService;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.settings.SettingsDtos.DefinitionView;
import com.algotrade.orderservice.settings.SettingsDtos.HistoryEntry;
import com.algotrade.orderservice.settings.SettingsDtos.SetValueRequest;
import com.algotrade.orderservice.settings.SettingsDtos.SettingView;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.Valid;

/**
 * A trader's own trading settings, on the side they are working on (their paper/live switch, see
 * {@code ModeFilter}): paper rules and live rules are kept apart, and a change to one never touches
 * the other. Reading needs only a valid token; changing needs {@code settings:own}. The user is
 * always the one in the token.
 */
@RestController
@RequestMapping("/api/settings")
public class SettingsController {

	private final SettingsService settings;
	private final TraderModeService modes;

	public SettingsController(SettingsService settings, TraderModeService modes) {
		this.settings = settings;
		this.modes = modes;
	}

	@GetMapping("/definitions")
	public List<DefinitionView> definitions() {
		return settings.definitions();
	}

	/** {@code brokers}: broker codes to resolve per-broker settings for, e.g. {@code ZERODHA,FYERS}. */
	@GetMapping("/me")
	public List<SettingView> mine(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) List<String> brokers) {
		return settings.forTrader(user.userId(), user.roles(), mode(user), brokers);
	}

	@PutMapping("/me/{key}")
	public SettingView set(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable String key,
			@Valid @RequestBody SetValueRequest request) {
		return settings.setOwn(user.userId(), user.roles(), mode(user), key, request.scope(), request.value(),
				request.reason());
	}

	@DeleteMapping("/me/{key}")
	public SettingView clear(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable String key,
			@RequestParam(required = false) String scope) {
		return settings.clearOwn(user.userId(), user.roles(), mode(user), key, scope, null);
	}

	@GetMapping("/me/history")
	public List<HistoryEntry> history(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String key) {
		return settings.ownHistory(user.userId(), mode(user), key);
	}

	/** The side the request is bound to (the filter's check of X-Trading-Mode), else the user's switch. */
	private TradingMode mode(AuthenticatedUser user) {
		return ModeContext.current().orElseGet(() -> modes.current(user.userId()));
	}
}
