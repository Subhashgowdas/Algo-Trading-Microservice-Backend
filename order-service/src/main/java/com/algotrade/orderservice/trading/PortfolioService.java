package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.broker.model.PriceRead;
import com.algotrade.orderservice.paper.PaperPriceBook;
import com.algotrade.orderservice.charges.ChargeAdjustmentView;
import com.algotrade.orderservice.charges.ChargesService;
import com.algotrade.orderservice.charges.DeliveryView;
import com.algotrade.orderservice.charges.FillChargeView;
import com.algotrade.orderservice.charges.HoldingCostView;
import com.algotrade.orderservice.charges.PlanChargesView;
import com.algotrade.orderservice.trading.TradingDtos.EventView;
import com.algotrade.orderservice.trading.TradingDtos.PlanList;
import com.algotrade.orderservice.trading.TradingDtos.PlanView;

/**
 * What a trader holds and did, read only: open positions (AlgoTrade's own and the live broker's),
 * holdings, plans, the order book, GTTs, journals and each plan's charges.
 */
@Service
public class PortfolioService {

	private static final Logger MISMATCH_LOG = LoggerFactory.getLogger(PortfolioService.class);

	private final BrokerSides sides;
	private final PlanViews views;
	private final ConversionCheck conversions;
	private final TradePlanRepository plans;
	private final BrokerOrderRepository orders;
	private final GttTriggerRepository gtts;
	private final OrderEventRepository events;
	private final ChargesService charges;
	private final Clock clock;
	/** Plans whose multiplier mismatch was logged already (once each). */
	private final Set<Long> multiplierAlerts = ConcurrentHashMap.newKeySet();

	PortfolioService(BrokerSides sides, PlanViews views, ConversionCheck conversions, TradePlanRepository plans,
			BrokerOrderRepository orders, GttTriggerRepository gtts, OrderEventRepository events, ChargesService charges,
			Clock clock) {
		this.sides = sides;
		this.views = views;
		this.conversions = conversions;
		this.plans = plans;
		this.orders = orders;
		this.gtts = gtts;
		this.events = events;
		this.charges = charges;
		this.clock = clock;
	}

	/**
	 * Open positions. AlgoTrade's own are its open plans (every one of them in {@code brokerCode},
	 * or at every broker when null), valued at the last price. A live broker's own list is read too:
	 * it shows positions made outside AlgoTrade as well, marked as not managed here.
	 */
	public TradingDtos.PositionsView positions(long userId, String brokerCode) {
		String code = brokerCode == null || brokerCode.isBlank() ? null : sides.brokerFor(brokerCode);
		Own own = own(userId, code);
		List<TradingDtos.BrokerPositionView> theirs = List.of();
		String brokerError = null;
		if (code != null) {
			Broker broker = sides.broker(code);
			try {
				Set<String> managed = own.positions().stream().map(o -> o.instrument() + "|" + o.product())
						.collect(Collectors.toSet());
				theirs = broker.account().positions(userId).stream()
						.map(b -> new TradingDtos.BrokerPositionView(b.instrument(), b.product(), b.quantity(),
								b.averagePrice(), b.lastPrice(), b.pnl(), b.overnight(),
								managed.contains(b.instrument() + "|" + b.product()), b.multiplier()))
						.toList();
			} catch (BrokerDataException e) {
				brokerError = e.getMessage();
			}
		}
		return new TradingDtos.PositionsView(own.asOf(), own.positions(), theirs, brokerError, own.priceError(),
				multiplierWarnings(own.open(), theirs));
	}

	/** AlgoTrade's own open positions at {@code brokerCode}, valued at the last price (no P&L without one). */
	public List<TradingDtos.OwnPosition> valued(long userId, String brokerCode) {
		return own(userId, sides.brokerFor(brokerCode)).positions();
	}

	/** @param priceError why the last prices could not be read (null: they were) */
	private record Own(Instant asOf, List<TradePlan> open, List<TradingDtos.OwnPosition> positions, String priceError) {}

	/** The open plans at {@code code} (null: at every broker), valued. */
	private Own own(long userId, String code) {
		Instant now = clock.instant();
		record Read(List<TradePlan> open, Map<Long, List<BrokerOrder>> orders, Map<Long, List<GttTrigger>> gtts) {}
		Read found = views.reading(() -> {
			List<TradePlan> open = plans.findByUserIdAndStatusInOrderByIdDesc(userId, EnumSet.of(PlanStatus.OPEN))
					.stream().filter(p -> code == null || code.equals(p.getBrokerCode())).toList();
			List<Long> ids = open.stream().map(TradePlan::getId).toList();
			return new Read(open,
					ids.isEmpty() ? Map.of() : orders.findByPlanIdInOrderById(ids).stream()
							.collect(Collectors.groupingBy(BrokerOrder::getPlanId)),
					ids.isEmpty() ? Map.of() : gtts.findByPlanIdInOrderById(ids).stream()
							.collect(Collectors.groupingBy(GttTrigger::getPlanId)));
		});
		Map<String, DayQuote> last = new HashMap<>();
		String priceError = null;
		Map<String, List<String>> byBroker = found.open().stream().collect(Collectors.groupingBy(
				TradePlan::getBrokerCode, TreeMap::new, Collectors.mapping(TradePlan::getInstrument, Collectors.toList())));
		for (var entry : byBroker.entrySet()) {
			Optional<Broker> broker = sides.find(entry.getKey());
			if (broker.isEmpty()) {
				continue;
			}
			PriceRead read = broker.get().prices().read(userId, entry.getValue().stream().distinct().toList());
			read.quotes().forEach((instrument, q) -> last.put(entry.getKey() + "|" + instrument, q));
			if (read.note() != null) {
				priceError = read.note();
			}
		}
		List<TradingDtos.OwnPosition> positions = found.open().stream().map(p -> {
			DayQuote quote = last.get(p.getBrokerCode() + "|" + p.getInstrument());
			BigDecimal price = quote == null ? null : quote.lastPrice();
			boolean typed = quote != null && PaperPriceBook.TYPED.equals(quote.source());
			BigDecimal pnl = price == null || p.getEntryFillPrice() == null ? null : p.profitAt(price);
			return new TradingDtos.OwnPosition(p.getId(), p.getBrokerCode(), p.getInstrument(), p.getSide(),
					p.getProduct(), p.getQuantity(), p.getEntryFillPrice(), price, typed, p.units(), pnl, p.getStopPrice(),
					p.getTargetPrice(), protection(found.orders().getOrDefault(p.getId(), List.of()),
							found.gtts().getOrDefault(p.getId(), List.of())),
					p.getConvertTo(), p.isExitRequested(), conversions.targets(p, now), p.getEntryFilledAt(),
					p.getBlockedAmount(), p.sectorOrUnderlying(), p.getStrategyId());
		}).toList();
		return new Own(now, found.open(), positions, priceError);
	}

	/** A plan decided with another multiplier than the broker counts: its risk and P&L are off. */
	private List<String> multiplierWarnings(List<TradePlan> open, List<TradingDtos.BrokerPositionView> theirs) {
		List<String> warnings = new ArrayList<>();
		for (TradePlan p : open) {
			theirs.stream().filter(b -> b.instrument().equals(p.getInstrument()) && b.multiplier() != null
					&& b.multiplier().compareTo(p.units()) != 0).findFirst().ifPresent(b -> {
						String text = BrokerProfile.name(p.getBrokerCode()) + " counts " + p.getInstrument() + " as "
								+ b.multiplier().stripTrailingZeros().toPlainString() + " units a quantity; plan " + p.getId()
								+ " was decided with " + p.units().stripTrailingZeros().toPlainString()
								+ ": its risk and P&L are off. Fix the multiplier in contracts.";
						warnings.add(text);
						if (multiplierAlerts.add(p.getId())) {
							MISMATCH_LOG.warn("Contract multiplier mismatch for user {}: {}", p.getUserId(), text);
						}
					});
		}
		return List.copyOf(warnings);
	}

	private static TradingDtos.Protection protection(List<BrokerOrder> planOrders, List<GttTrigger> planGtts) {
		boolean gtt = planGtts.stream().anyMatch(g -> g.getRole() == GttTrigger.Role.PROTECT
				&& EnumSet.of(GttTrigger.State.PENDING_SEND, GttTrigger.State.UNKNOWN, GttTrigger.State.ACTIVE)
						.contains(g.getState()));
		if (gtt) {
			return TradingDtos.Protection.GTT;
		}
		boolean stop = planOrders.stream().anyMatch(o -> o.getRole() == OrderRole.STOP
				&& EnumSet.of(OrderStatus.PENDING_SEND, OrderStatus.UNKNOWN, OrderStatus.OPEN).contains(o.getStatus()));
		return stop ? TradingDtos.Protection.ORDERS : TradingDtos.Protection.NONE;
	}

	/** The shares in a live broker's demat account (paper has none). */
	public TradingDtos.HoldingsView holdings(long userId, String brokerCode) {
		Broker broker = sides.broker(sides.brokerFor(brokerCode));
		Instant now = clock.instant();
		try {
			return new TradingDtos.HoldingsView(now, broker.account().holdings(userId), null);
		} catch (BrokerDataException e) {
			return new TradingDtos.HoldingsView(now, List.of(), e.getMessage());
		}
	}

	/** The shares expired stock contracts delivered; {@code brokerCode} null: at every broker of the side. */
	@Transactional(readOnly = true)
	public List<DeliveryView> deliveries(long userId, String brokerCode) {
		String code = brokerCode == null || brokerCode.isBlank() ? null : sides.brokerFor(brokerCode);
		return charges.deliveries(userId).stream().filter(d -> code == null || code.equals(d.brokerCode())).toList();
	}

	@Transactional(readOnly = true)
	public PlanView plan(long userId, long planId) {
		return views.view(views.find(userId, planId));
	}

	@Transactional(readOnly = true)
	public List<PlanView> plans(long userId, PlanList which) {
		List<TradePlan> found = switch (which) {
			case OPEN -> plans.findByUserIdAndStatusInOrderByIdDesc(userId, PlanStatus.ACTIVE);
			case RECENT -> plans.findByUserIdOrderByIdDesc(userId, Limit.of(50));
			case TODAY -> {
				Instant dayStart = dayStart();
				yield plans.findByUserIdOrderByIdDesc(userId, Limit.of(200)).stream()
						.filter(p -> p.getStatus().isActive() || !p.getCreatedAt().isBefore(dayStart)
								|| (p.getClosedAt() != null && !p.getClosedAt().isBefore(dayStart)))
						.toList();
			}
		};
		List<Long> ids = found.stream().map(TradePlan::getId).toList();
		Map<Long, List<BrokerOrder>> byPlan = found.isEmpty() ? Map.of()
				: orders.findByPlanIdInOrderById(ids).stream().collect(Collectors.groupingBy(BrokerOrder::getPlanId));
		Map<Long, List<GttTrigger>> gttsByPlan = found.isEmpty() ? Map.of()
				: gtts.findByPlanIdInOrderById(ids).stream().collect(Collectors.groupingBy(GttTrigger::getPlanId));
		return found.stream().map(p -> PlanView.of(p, byPlan.getOrDefault(p.getId(), List.of()),
				gttsByPlan.getOrDefault(p.getId(), List.of()))).toList();
	}

	/** The order book: today's orders (in the trading zone) and older ones still live, newest first. */
	@Transactional(readOnly = true)
	public List<TradingDtos.BookOrder> orders(long userId) {
		List<BrokerOrder> found = orders.book(userId, dayStart(),
				EnumSet.of(OrderStatus.PENDING_SEND, OrderStatus.UNKNOWN, OrderStatus.OPEN), Limit.of(500));
		Map<Long, TradePlan> byId = found.isEmpty() ? Map.of()
				: plans.findAllById(found.stream().map(BrokerOrder::getPlanId).distinct().toList()).stream()
						.collect(Collectors.toMap(TradePlan::getId, p -> p));
		return found.stream().filter(o -> byId.containsKey(o.getPlanId()))
				.map(o -> TradingDtos.BookOrder.of(o, byId.get(o.getPlanId()))).toList();
	}

	/** One order's journal: every state it went through, with the broker's words. */
	@Transactional(readOnly = true)
	public List<EventView> orderEvents(long userId, long orderId) {
		orders.findByIdAndUserId(orderId, userId)
				.orElseThrow(() -> new TradingException(TradingError.ORDER_NOT_FOUND, "No order " + orderId));
		return events.findByOrderIdAndUserIdOrderById(orderId, userId).stream().map(EventView::of).toList();
	}

	/** The user's GTTs, newest first: live ones and the last that fired, ended or were deleted. */
	@Transactional(readOnly = true)
	public List<TradingDtos.GttView> gtts(long userId) {
		return gtts.findByUserIdOrderByIdDesc(userId, Limit.of(50)).stream().map(TradingDtos.GttView::of).toList();
	}

	@Transactional(readOnly = true)
	public List<EventView> events(long userId, long planId) {
		views.find(userId, planId);
		return events.findByPlanIdAndUserIdOrderById(planId, userId).stream().map(EventView::of).toList();
	}

	/** Rebuilds the plan from its journal alone and compares with the tables. */
	@Transactional(readOnly = true)
	public TradingDtos.JournalCheck journalCheck(long userId, long planId) {
		TradePlan plan = views.find(userId, planId);
		JournalReplay.Replayed replayed = JournalReplay.replay(events.findByPlanIdAndUserIdOrderById(planId, userId));
		List<String> differences = JournalReplay.differences(replayed, plan, orders.findByPlanIdOrderById(planId));
		return new TradingDtos.JournalCheck(differences.isEmpty(), replayed.planStatus(), differences);
	}

	/**
	 * What each fill of the plan paid, as recorded when it filled, the corrections since (same-day netting), what
	 * holding it cost (MTF), and its settlement at expiry.
	 */
	public PlanChargesView planCharges(long userId, long planId) {
		return views.reading(() -> {
			TradePlan plan = views.find(userId, planId);
			return new PlanChargesView(
					charges.ofPlan(planId).stream().map(FillChargeView::of).toList(),
					charges.adjustmentsOfPlan(planId).stream().map(ChargeAdjustmentView::of).toList(),
					charges.holdingOfPlan(planId).stream().map(HoldingCostView::of).toList(),
					charges.settlementOfPlan(planId).map(com.algotrade.orderservice.charges.ExpirySettlementView::of)
							.orElse(null),
					plan.getCharges());
		});
	}

	/** Today's start in the trading zone. */
	private Instant dayStart() {
		return LocalDate.ofInstant(clock.instant(), clock.getZone()).atStartOfDay(clock.getZone()).toInstant();
	}
}
