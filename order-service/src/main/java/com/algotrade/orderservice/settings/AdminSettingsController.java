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
import com.algotrade.orderservice.settings.SettingsDtos.LockEntry;
import com.algotrade.orderservice.settings.SettingsDtos.LockRequest;
import com.algotrade.orderservice.settings.SettingsDtos.OverridableRequest;
import com.algotrade.orderservice.settings.SettingsDtos.SetValueRequest;
import com.algotrade.orderservice.settings.SettingsDtos.SettingView;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.Valid;

/**
 * Platform trading defaults: the values every trader starts from (live values, and the default on
 * paper too), and the admin's locks on live trading. Needs {@code settings:defaults}.
 */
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

	// ---------------------------------------------------------------- locks (live trading only)

	/** The locks in force on one trader ({@code userId}) or on one role ({@code role}): give exactly one. */
	@GetMapping("/locks")
	public List<LockEntry> locks(@RequestParam(required = false) Long userId,
			@RequestParam(required = false) String role) {
		return settings.locksOf(userId, role);
	}

	/**
	 * Locks a setting on live for a trader or a role: the body's {@code value} pins that value, none
	 * pins the role's default. The trader cannot change it until it is released.
	 */
	@PutMapping("/{key}/lock")
	public List<LockEntry> lock(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable String key,
			@RequestParam(required = false) Long userId, @RequestParam(required = false) String role,
			@Valid @RequestBody(required = false) LockRequest request) {
		LockRequest body = request == null ? new LockRequest(null, null, null) : request;
		return settings.lock(admin.userId(), userId, role, key, body.scope(), body.value(), body.reason());
	}

	@DeleteMapping("/{key}/lock")
	public List<LockEntry> unlock(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable String key,
			@RequestParam(required = false) Long userId, @RequestParam(required = false) String role,
			@RequestParam(required = false) String scope) {
		return settings.unlock(admin.userId(), userId, role, key, scope, null);
	}

	/** Every lock and release on a trader or a role, newest first. */
	@GetMapping("/locks/history")
	public List<LockEntry> lockHistory(@RequestParam(required = false) Long userId,
			@RequestParam(required = false) String role, @RequestParam(required = false) String key) {
		return settings.lockHistory(userId, role, key);
	}
}
