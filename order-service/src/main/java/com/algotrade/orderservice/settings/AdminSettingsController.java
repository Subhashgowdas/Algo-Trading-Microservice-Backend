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
import com.algotrade.orderservice.settings.SettingsDtos.OverridableRequest;
import com.algotrade.orderservice.settings.SettingsDtos.SetValueRequest;
import com.algotrade.orderservice.settings.SettingsDtos.SettingView;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.Valid;

/** Platform trading defaults: the values every trader starts from. Needs {@code settings:defaults}. */
@RestController
@RequestMapping("/api/admin/settings")
public class AdminSettingsController {

	private final SettingsService settings;

	public AdminSettingsController(SettingsService settings) {
		this.settings = settings;
	}

	@GetMapping
	public List<SettingView> platform(@RequestParam(required = false) List<String> brokers) {
		return settings.forPlatform(brokers);
	}

	@PutMapping("/{key}")
	public SettingView set(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable String key,
			@Valid @RequestBody SetValueRequest request) {
		return settings.setPlatform(admin.userId(), key, request.scope(), request.value(), request.reason());
	}

	@DeleteMapping("/{key}")
	public SettingView reset(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable String key,
			@RequestParam(required = false) String scope) {
		return settings.clearPlatform(admin.userId(), key, scope, null);
	}

	@PutMapping("/{key}/overridable")
	public DefinitionView overridable(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable String key,
			@RequestBody OverridableRequest request) {
		return settings.setOverridable(admin.userId(), key, request.traderOverridable());
	}

	@GetMapping("/history")
	public List<HistoryEntry> history(@RequestParam(required = false) String key) {
		return settings.platformHistory(key);
	}
}
