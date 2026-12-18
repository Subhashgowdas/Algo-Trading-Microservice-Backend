package com.algotrade.orderservice.trading;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.killswitch.KillSwitchView;
import com.algotrade.orderservice.trading.TradingDtos.KillSwitchBody;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.Valid;

/**
 * The platform kill switch (scope {@code settings:defaults}): stops new entries for every trader
 * and cancels their waiting entries. Open positions keep their stops. Released at once.
 */
@RestController
@RequestMapping("/api/admin/trading/kill-switch")
public class AdminTradingController {

	private final TradingService trading;

	public AdminTradingController(TradingService trading) {
		this.trading = trading;
	}

	@GetMapping
	public KillSwitchView platform() {
		return trading.platformView();
	}

	@PostMapping
	public KillSwitchView engage(@AuthenticationPrincipal AuthenticatedUser admin,
			@Valid @RequestBody(required = false) KillSwitchBody body) {
		return trading.engagePlatformKillSwitch(admin.userId(), body == null ? null : body.reason());
	}

	@DeleteMapping
	public KillSwitchView release(@AuthenticationPrincipal AuthenticatedUser admin) {
		return trading.releasePlatformKillSwitch(admin.userId());
	}
}
