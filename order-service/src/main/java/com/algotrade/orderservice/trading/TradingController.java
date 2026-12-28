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

import com.algotrade.orderservice.charges.DeliveryView;
import com.algotrade.orderservice.charges.PlanChargesView;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.killswitch.KillSwitchView;
import com.algotrade.orderservice.trading.TradingDtos.BrokerChoices;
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

	private final BrokerSides sides;
	private final PlanService plans;
	private final BulkActions bulk;
	private final PortfolioService portfolio;
	private final StatusService status;

	public TradingController(BrokerSides sides, PlanService plans, BulkActions bulk, PortfolioService portfolio,
			StatusService status) {
		this.sides = sides;
		this.plans = plans;
		this.bulk = bulk;
		this.portfolio = portfolio;
		this.status = status;
	}

	/** The brokers a plan can name on the side you are working on: PAPER, or the live brokers switched on (ZERODHA). */
	@GetMapping("/brokers")
	public List<String> brokers() {
		return sides.codes();
	}

	/** The live brokers switched on here, whichever side you are working on: those a trader can choose to trade with. */
	@GetMapping("/brokers/live")
	public List<String> liveBrokers() {
		return sides.live();
	}

	/**
	 * What a plan entry on this broker can choose: products (with the one used when none is named, per
	 * exchange), varieties and validities. The ticket builds its "More" options from this.
	 */
	@GetMapping("/brokers/{code}/choices")
	public BrokerChoices choices(@PathVariable String code) {
		return plans.choices(code);
	}

	@PostMapping("/plans/check")
	public Decision check(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody PlanBody body) {
		return plans.check(user.userId(), user.roles(), body.toRequest());
	}

	@PostMapping("/plans")
	public PlanView submit(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody PlanBody body) {
		return plans.submit(user.userId(), user.roles(), body.toRequest(), body.clientKey());
	}

	@GetMapping("/plans")
	public List<PlanView> plans(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(defaultValue = "TODAY") PlanList view) {
		return portfolio.plans(user.userId(), view);
	}

	/** The order book: today's orders and older ones still live, newest first. */
	@GetMapping("/orders")
	public List<TradingDtos.BookOrder> orders(@AuthenticationPrincipal AuthenticatedUser user) {
		return portfolio.orders(user.userId());
	}

	/** One order's journal. */
	@GetMapping("/orders/{id}/events")
	public List<EventView> orderEvents(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		return portfolio.orderEvents(user.userId(), id);
	}

	/** Your GTTs, newest first (live ones, and the last that fired, ended or were deleted). */
	@GetMapping("/gtts")
	public List<TradingDtos.GttView> gtts(@AuthenticationPrincipal AuthenticatedUser user) {
		return portfolio.gtts(user.userId());
	}

	/**
	 * Open positions: AlgoTrade's own (open plans) and, at a live broker, the broker's list (positions
	 * made elsewhere are shown as not managed here). {@code broker} empty: AlgoTrade's at every broker.
	 */
	@GetMapping("/positions")
	public TradingDtos.PositionsView positions(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) @Size(max = 20) String broker) {
		return portfolio.positions(user.userId(), broker);
	}

	/**
	 * Closes every open position at one broker at market (none named: the side's own). Each is answered on its
	 * own: one refused does not hold up the rest.
	 */
	@PostMapping("/positions/exit-all")
	public List<TradingDtos.BulkResult> exitAll(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) @Size(max = 20) String broker) {
		return bulk.exitAll(user.userId(), broker);
	}

	/** Cancels every entry still waiting at one broker; stops and targets of open positions stay. */
	@PostMapping("/orders/cancel-all")
	public List<TradingDtos.BulkResult> cancelAll(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) @Size(max = 20) String broker) {
		return bulk.cancelAll(user.userId(), broker);
	}

	/** The shares in a live broker's demat account. */
	@GetMapping("/holdings")
	public TradingDtos.HoldingsView holdings(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam @Size(max = 20) String broker) {
		return portfolio.holdings(user.userId(), broker);
	}

	/** The shares your stock futures and options delivered when they expired. */
	@GetMapping("/deliveries")
	public List<DeliveryView> deliveries(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) @Size(max = 20) String broker) {
		return portfolio.deliveries(user.userId(), broker);
	}

	@GetMapping("/plans/{id}")
	public PlanView plan(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		return portfolio.plan(user.userId(), id);
	}

	/**
	 * What each of the plan's fills paid in brokerage, taxes and fees, worked out when it filled, and
	 * the corrections since (shares bought and sold the same day are charged as intraday).
	 */
	@GetMapping("/plans/{id}/charges")
	public com.algotrade.orderservice.charges.PlanChargesView charges(@AuthenticationPrincipal AuthenticatedUser user,
			@PathVariable long id) {
		return portfolio.planCharges(user.userId(), id);
	}

	@GetMapping("/plans/{id}/events")
	public List<EventView> events(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		return portfolio.events(user.userId(), id);
	}

	/**
	 * Converts an open position's product (MIS to CNC or NRML, or back on the day it opened). Its stop
	 * and target come off, the broker re-books it, and they go back in the new product. 409
	 * INSUFFICIENT_MARGIN when the new product needs more than the available margin.
	 */
	@PostMapping("/plans/{id}/convert")
	public PlanView convert(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id,
			@Valid @RequestBody TradingDtos.ConvertBody body) {
		return plans.convert(user.userId(), user.roles(), id, body.product());
	}

	@PostMapping("/plans/{id}/exit")
	public PlanView exit(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		return plans.exit(user.userId(), id);
	}

	/**
	 * Settles an open future or option whose contract has stopped trading, at the settlement price given:
	 * for one AlgoTrade does not settle itself (MCX, CDS, BCD), or whose price could not be read. 409
	 * CONTRACT_NOT_EXPIRED while it still trades.
	 */
	@PostMapping("/plans/{id}/settle")
	public PlanView settle(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id,
			@Valid @RequestBody TradingDtos.SettleBody body) {
		return plans.settle(user.userId(), id, body);
	}

	/**
	 * New prices for a waiting or open plan. 409 CHANGE_REFUSED says which rule it breaks (a change
	 * may lower the risk, never raise it); the plan takes the prices once the broker shows them.
	 */
	@PostMapping("/plans/{id}/change")
	public PlanView change(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id,
			@Valid @RequestBody TradingDtos.ChangeBody body) {
		return plans.change(user.userId(), user.roles(), id, body);
	}

	@PostMapping("/plans/{id}/cancel")
	public PlanView cancel(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
		return plans.cancel(user.userId(), id);
	}

	/** The plan rebuilt from its journal alone, compared with what is stored (they must agree). */
	@GetMapping("/plans/{id}/journal-check")
	public TradingDtos.JournalCheck journalCheck(@AuthenticationPrincipal AuthenticatedUser user,
			@PathVariable long id) {
		return portfolio.journalCheck(user.userId(), id);
	}

	/**
	 * A kill switch: {@code scope} ALL (default: stop everything, paper and live), PAPER, or a live
	 * broker such as ZERODHA. Works whichever side you are on.
	 */
	@GetMapping("/kill-switch")
	public KillSwitchView killSwitch(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) @Size(max = 20) String scope) {
		return status.killSwitch(user.userId(), scope);
	}

	/** Stops new entries on the scope now and cancels entries still waiting there. Open positions keep their stops. */
	@PostMapping("/kill-switch")
	public KillSwitchView engageKillSwitch(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) @Size(max = 20) String scope,
			@Valid @RequestBody(required = false) KillSwitchBody body) {
		return status.engageKillSwitch(user.userId(), scope, body == null ? null : body.reason());
	}

	/**
	 * Releases it: PAPER at once; a live account or ALL at once when pre-commitment is off, else from
	 * the next day ({@code releaseAt}).
	 */
	@DeleteMapping("/kill-switch")
	public KillSwitchView releaseKillSwitch(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) @Size(max = 20) String scope) {
		return status.releaseKillSwitch(user.userId(), user.roles(), scope);
	}

	/**
	 * Limits left for today, why trading is stopped (if it is), the kill switch, and the account at
	 * {@code broker}: on paper PAPER, in live a live broker such as ZERODHA (its funds now). None named:
	 * the side's own.
	 */
	@GetMapping("/status")
	public StatusView status(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(name = "broker", required = false) @Size(max = 30) String broker) {
		return status.status(user.userId(), user.roles(), broker);
	}
}
