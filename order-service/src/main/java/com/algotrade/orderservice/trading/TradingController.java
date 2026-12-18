package com.algotrade.orderservice.trading;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.killswitch.KillSwitchView;
import com.algotrade.orderservice.trading.TradingDtos.EventView;
import com.algotrade.orderservice.trading.TradingDtos.KillSwitchBody;
import com.algotrade.orderservice.trading.TradingDtos.PlanBody;
import com.algotrade.orderservice.trading.TradingDtos.PlanList;
import com.algotrade.orderservice.trading.TradingDtos.PlanView;
import com.algotrade.orderservice.trading.TradingDtos.StatusView;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;

/**
 * Trade plans: check, submit, exit, cancel. Reading needs {@code broker:read}; anything that
 * places or changes orders needs {@code broker:trade}. The user is always the one in the token.
 * <p>
 * Submitting answers 200 with the plan either way: status PENDING_ENTRY or OPEN when accepted,
 * REJECTED with the failed checks when not (a refusal is a normal answer, not an error). The
 * same {@code clientKey} again answers with the first plan and places nothing.
 */
@RestController
@RequestMapping("/api/trading")
public class TradingController {

	private final TradingService trading;

	public TradingController(TradingService trading) {
		this.trading = trading;
	}

	/** The brokers a plan can name: PAPER, then the live brokers switched on (e.g. ZERODHA). */
	@GetMapping("/brokers")
	public List<String> brokers() {
		return trading.brokers();
	}

	@PostMapping("/plans/check")
	public Decision check(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody PlanBody body) {
		return trading.check(user.userId(), body.toRequest());
	}

	@PostMapping("/plans")
	public PlanView submit(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody PlanBody body) {
		return trading.submit(user.userId(), body.toRequest(), body.clientKey());
	}

	@GetMapping("/plans")
	public List<PlanView> plans(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(defaultValue = "TODAY") PlanList view) {
		return trading.plans(user.userId(), view);
	}

	@GetMapping("/plans/{id}")
	public PlanView plan(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		return trading.plan(user.userId(), id);
	}

	@GetMapping("/plans/{id}/events")
	public List<EventView> events(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		return trading.events(user.userId(), id);
	}

	@PostMapping("/plans/{id}/exit")
	public PlanView exit(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		return trading.exit(user.userId(), id);
	}

	@PostMapping("/plans/{id}/cancel")
	public PlanView cancel(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		return trading.cancel(user.userId(), id);
	}

	/** The plan rebuilt from its journal alone, compared with what is stored (they must agree). */
	@GetMapping("/plans/{id}/journal-check")
	public TradingDtos.JournalCheck journalCheck(@AuthenticationPrincipal AuthenticatedUser user,
			@PathVariable long id) {
		return trading.journalCheck(user.userId(), id);
	}

	@GetMapping("/kill-switch")
	public KillSwitchView killSwitch(@AuthenticationPrincipal AuthenticatedUser user) {
		return trading.status(user.userId()).killSwitch();
	}

	/** Stops new entries now and cancels entries still waiting. Open positions keep their stops. */
	@PostMapping("/kill-switch")
	public KillSwitchView engageKillSwitch(@AuthenticationPrincipal AuthenticatedUser user,
			@Valid @RequestBody(required = false) KillSwitchBody body) {
		return trading.engageKillSwitch(user.userId(), body == null ? null : body.reason());
	}

	/** Releases it: at once when pre-commitment is off, else from the next day ({@code releaseAt}). */
	@DeleteMapping("/kill-switch")
	public KillSwitchView releaseKillSwitch(@AuthenticationPrincipal AuthenticatedUser user) {
		return trading.releaseKillSwitch(user.userId());
	}

	/**
	 * Limits left for today, why trading is stopped (if it is), the kill switch, and the account at
	 * {@code broker}: PAPER (default) or a live broker such as ZERODHA (its funds now).
	 */
	@GetMapping("/status")
	public StatusView status(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(name = "broker", required = false) @Size(max = 30) String broker) {
		return trading.status(user.userId(), broker);
	}
}
