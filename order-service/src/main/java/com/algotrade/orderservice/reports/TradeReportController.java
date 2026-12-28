package com.algotrade.orderservice.reports;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.charges.FillCharge;
import com.algotrade.orderservice.charges.FillChargeRepository;
import com.algotrade.orderservice.reports.TradeReport.ClosedTrade;
import com.algotrade.orderservice.trading.BrokerSides;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.PlanStatus;
import com.algotrade.orderservice.trading.TradePlan;
import com.algotrade.orderservice.trading.TradePlanRepository;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.constraints.Size;

/**
 * The trader's statements for a period, on the side they are working on. {@code from} and {@code to} are days
 * (IST), at most 366; by default the last 30.
 */
@RestController
@RequestMapping("/api/trading/reports")
@Transactional(readOnly = true)
public class TradeReportController {

	/** A fill of the tradebook. {@code charges} null: not recorded. */
	public record TradebookRow(long orderId, long planId, String instrument, OrderSide side, int quantity,
			BigDecimal price, BigDecimal value, BigDecimal charges, Instant filledAt) {

		static TradebookRow of(FillCharge f) {
			return new TradebookRow(f.getOrderId(), f.getPlanId(), f.getInstrument(), f.getSide(), f.getQuantity(),
					f.getPrice(), f.getTurnover(), f.getTotal(), f.getFilledAt());
		}
	}

	private final TradePlanRepository plans;
	private final FillChargeRepository fills;
	private final TradeResults results;
	private final BrokerSides sides;
	private final Clock clock;

	TradeReportController(TradePlanRepository plans, FillChargeRepository fills, TradeResults results, BrokerSides sides,
			Clock clock) {
		this.plans = plans;
		this.fills = fills;
		this.results = results;
		this.sides = sides;
		this.clock = clock;
	}

	/** The trades closed in the period, with their income tax heads. */
	@GetMapping("/trades")
	public TradeReport trades(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
			@RequestParam(required = false) @Size(max = 20) String broker) {
		DayRange days = days(from, to);
		String brokerCode = sides.brokerFor(broker);
		return TradeReport.of(days, brokerCode, plans
				.findByUserIdAndStatusAndClosedAtGreaterThanEqualAndClosedAtLessThanOrderById(user.userId(), PlanStatus.CLOSED,
						results.startOf(days.from()), results.startOf(days.to().plusDays(1)))
				.stream().filter(p -> brokerCode.equals(p.getBrokerCode())).sorted(Comparator.comparing(TradePlan::getClosedAt))
				.map(p -> ClosedTrade.of(p, clock.getZone())).toList());
	}

	/** Every fill of the period, in the order they were made. */
	@GetMapping("/tradebook")
	public List<TradebookRow> tradebook(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
			@RequestParam(required = false) @Size(max = 20) String broker) {
		DayRange days = days(from, to);
		return fills.findByUserIdAndBrokerCodeAndFilledAtGreaterThanEqualAndFilledAtLessThanOrderById(user.userId(),
				sides.brokerFor(broker), results.startOf(days.from()), results.startOf(days.to().plusDays(1))).stream()
				.map(TradebookRow::of).toList();
	}

	private DayRange days(LocalDate from, LocalDate to) {
		return DayRange.last(30, from, to, LocalDate.now(clock));
	}
}
