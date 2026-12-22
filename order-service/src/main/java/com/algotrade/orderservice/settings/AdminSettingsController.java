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

	/** The values set for {@code role} (e.g. ROLE_TRADER); empty where nothing is set yet. */
	@GetMapping
	public List<SettingView> forRole(@RequestParam String role, @RequestParam(required = false) List<String> brokers) {
		return settings.forRole(role, brokers);
	}

	@PutMapping("/{key}")
	public SettingView set(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable String key,
			@RequestParam String role, @Valid @RequestBody SetValueRequest request) {
		return settings.setForRole(admin.userId(), role, key, request.scope(), request.value(), request.reason());
	}

	@DeleteMapping("/{key}")
	public SettingView reset(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable String key,
			@RequestParam String role, @RequestParam(required = false) String scope) {
		return settings.clearForRole(admin.userId(), role, key, scope, null);
	}

	@PutMapping("/{key}/overridable")
	public DefinitionView overridable(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable String key,
			@RequestBody OverridableRequest request) {
		return settings.setOverridable(admin.userId(), key, request.traderOverridable());
	}

	@GetMapping("/history")
	public List<HistoryEntry> history(@RequestParam String role, @RequestParam(required = false) String key) {
		return settings.roleHistory(role, key);
	}
}
