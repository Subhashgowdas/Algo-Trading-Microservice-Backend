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

import com.algotrade.orderservice.settings.SettingsDtos.DefinitionView;
import com.algotrade.orderservice.settings.SettingsDtos.HistoryEntry;
import com.algotrade.orderservice.settings.SettingsDtos.SetValueRequest;
import com.algotrade.orderservice.settings.SettingsDtos.SettingView;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.Valid;

/**
 * A trader's own trading settings. Reading needs only a valid token; changing needs
 * {@code settings:own}. The user is always the one in the token.
 */
@RestController
@RequestMapping("/api/settings")
public class SettingsController {

	private final SettingsService settings;

	public SettingsController(SettingsService settings) {
		this.settings = settings;
	}

	@GetMapping("/definitions")
	public List<DefinitionView> definitions() {
		return settings.definitions();
	}

	/** {@code brokers}: broker codes to resolve per-broker settings for, e.g. {@code ZERODHA,FYERS}. */
	@GetMapping("/me")
	public List<SettingView> mine(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) List<String> brokers) {
		return settings.forTrader(user.userId(), user.roles(), brokers);
	}

	@PutMapping("/me/{key}")
	public SettingView set(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable String key,
			@Valid @RequestBody SetValueRequest request) {
		return settings.setOwn(user.userId(), user.roles(), key, request.scope(), request.value(), request.reason());
	}

	@DeleteMapping("/me/{key}")
	public SettingView clear(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable String key,
			@RequestParam(required = false) String scope) {
		return settings.clearOwn(user.userId(), user.roles(), key, scope, null);
	}

	@GetMapping("/me/history")
	public List<HistoryEntry> history(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String key) {
		return settings.ownHistory(user.userId(), key);
	}
}
