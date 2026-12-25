package com.algotrade.orderservice.basket;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.basket.BasketDtos.BasketBody;
import com.algotrade.orderservice.basket.BasketDtos.BasketView;
import com.algotrade.orderservice.basket.BasketDtos.CheckView;
import com.algotrade.orderservice.basket.BasketDtos.ItemCheck;
import com.algotrade.orderservice.basket.BasketDtos.ItemEntry;
import com.algotrade.orderservice.basket.BasketDtos.ItemResult;
import com.algotrade.orderservice.basket.BasketDtos.ItemView;
import com.algotrade.orderservice.basket.BasketDtos.Outcome;
import com.algotrade.orderservice.basket.BasketDtos.PlaceView;
import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.model.BasketMargin;
import com.algotrade.orderservice.broker.model.MarginOrder;
import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.trading.OrderRole;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderType;
import com.algotrade.orderservice.trading.PlanStatus;
import com.algotrade.orderservice.trading.TradePlan;
import com.algotrade.orderservice.trading.TradePlanRepository;
import com.algotrade.orderservice.trading.TradingDtos.OrderView;
import com.algotrade.orderservice.trading.TradingDtos.PlanView;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;
import com.algotrade.orderservice.trading.BrokerSides;
import com.algotrade.orderservice.trading.PlanService;
import com.algotrade.orderservice.trading.PortfolioService;

/**
 * Baskets: saved sets of plans for one broker. Checking one decides each item alone, as the engine
 * would now, and prices those it would take together (Zerodha's basket margin counts the hedge
 * benefit; paper sets aside each entry's full value). Placing goes through the items in order,
 * each a plan of its own under every rule, and stops at the first one refused or failed, so a
 * hedge is never left with one leg placed blindly: what was placed is shown, the rest is not sent.
 * Kite has no endpoint that places a basket; each order goes on its own.
 */
@Service
public class BasketService {

	private final BasketRepository baskets;
	private final TradePlanRepository plans;
	private final PlanService planning;
	private final PortfolioService portfolio;
	private final BrokerSides sides;
	private final Clock clock;
	private final TransactionTemplate tx;

	public BasketService(BasketRepository baskets, TradePlanRepository plans, PlanService planning,
			PortfolioService portfolio, BrokerSides sides, Clock clock, PlatformTransactionManager transactions) {
		this.baskets = baskets;
		this.plans = plans;
		this.planning = planning;
		this.portfolio = portfolio;
		this.sides = sides;
		this.clock = clock;
		this.tx = new TransactionTemplate(transactions);
	}

	// ---------------------------------------------------------------- saved baskets

	public List<BasketView> list(long userId) {
		return tx.execute(status -> {
			List<Basket> found = baskets.findByUserIdOrderByName(userId);
			Map<Long, PlanStatus> statuses = statuses(found.stream().flatMap(b -> b.getItems().stream()).toList());
			return found.stream().map(b -> view(b, statuses)).toList();
		});
	}

	public BasketView get(long userId, long basketId) {
		return tx.execute(status -> {
			Basket basket = owned(userId, basketId);
			return view(basket, statuses(basket.getItems()));
		});
	}

	public BasketView create(long userId, BasketBody body) {
		String broker = broker(body.brokerCode());
		String name = body.name().trim();
		return tx.execute(status -> {
			if (baskets.countByUserId(userId) >= BasketDtos.MAX_BASKETS) {
				throw new TradingException(TradingError.BASKET_LIMIT, "You can keep up to " + BasketDtos.MAX_BASKETS
						+ " baskets; delete one first.");
			}
			requireFreeName(userId, name, null);
			Basket basket = Basket.create(userId, name, broker, clock.instant());
			basket.replaceItems(ids(body.items()), requests(body.items()), clock.instant());
			baskets.save(basket);
			return view(basket, Map.of());
		});
	}

	/** Saves the basket whole: name, broker and items in order. */
	public BasketView update(long userId, long basketId, BasketBody body) {
		String broker = broker(body.brokerCode());
		String name = body.name().trim();
		return tx.execute(status -> {
			Basket basket = owned(userId, basketId);
			requireFreeName(userId, name, basketId);
			Set<Long> known = basket.getItems().stream().map(BasketItem::getId).collect(Collectors.toSet());
			for (ItemEntry entry : body.items()) {
				if (entry.id() != null && !known.contains(entry.id())) {
					throw new TradingException(TradingError.ITEM_NOT_FOUND, "Basket " + basketId + " has no item " + entry.id()
							+ ".");
				}
			}
			Set<Long> seen = new HashSet<>();
			for (ItemEntry entry : body.items()) {
				if (entry.id() != null && !seen.add(entry.id())) {
					throw new TradingException(TradingError.ITEM_TWICE, "Item " + entry.id() + " is in the basket twice.");
				}
			}
			basket.rename(name, broker, clock.instant());
			basket.replaceItems(ids(body.items()), requests(body.items()), clock.instant());
			baskets.saveAndFlush(basket);
			return view(basket, statuses(basket.getItems()));
		});
	}

	/** Deletes the basket. Plans it placed stay, as every plan does. */
	public void delete(long userId, long basketId) {
		tx.executeWithoutResult(status -> baskets.delete(owned(userId, basketId)));
	}

	// ---------------------------------------------------------------- checking

	/**
	 * Each item decided alone, as the engine would now (no order is placed), then the margin of
	 * those it would take, priced together, against the money free at the broker.
	 */
	public CheckView check(long userId, Set<String> roles, long basketId) {
		Basket basket = tx.execute(status -> {
			Basket found = owned(userId, basketId);
			found.getItems().size();
			return found;
		});
		String broker = basket.getBrokerCode();
		List<ItemCheck> checks = new ArrayList<>();
		List<MarginOrder> orders = new ArrayList<>();
		List<Integer> priced = new ArrayList<>();
		List<BigDecimal> paperBlocked = new ArrayList<>();
		for (BasketItem item : basket.getItems()) {
			PlanRequest asked = item.getRequest().toPlan(broker, null).toRequest();
			Decision decision;
			PlanRequest resolved;
			try {
				resolved = planning.resolve(asked);
				decision = planning.check(userId, roles, asked);
			} catch (TradingException e) {
				checks.add(new ItemCheck(item.getId(), null, null, e.getCode(), e.getMessage()));
				continue;
			}
			checks.add(new ItemCheck(item.getId(), decision, null, null, null));
			if (decision.approved() && decision.quantity() > 0 && decision.entryPrice() != null) {
				boolean market = resolved.entryType() == EntryType.MARKET;
				orders.add(new MarginOrder(resolved.instrument(), resolved.side() == Side.LONG ? OrderSide.BUY
						: OrderSide.SELL, market ? OrderType.MARKET : OrderType.LIMIT, resolved.choices().product(),
						decision.quantity(), market ? null : decision.entryPrice(), null));
				priced.add(checks.size() - 1);
				paperBlocked.add(decision.blockedAmount());
			}
		}
		BasketMargin margin = null;
		String note;
		if (BrokerSides.PAPER.equals(broker)) {
			BigDecimal total = paperBlocked.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
			margin = new BasketMargin(total, total, paperBlocked);
			note = "Paper sets aside what each entry needs alone (its feed broker's margin, or its full value when that"
					+ " cannot be read); there is no hedge benefit.";
		} else if (orders.isEmpty()) {
			note = "No item would be taken now, so there is no margin to price.";
		} else {
			try {
				margin = planning.basketMargin(userId, broker, orders);
				note = margin == null ? brokerName(broker) + " cannot price a basket together."
						: "Priced together by " + brokerName(broker) + ", counting your open positions.";
			} catch (TradingException e) {
				note = "The margin could not be read: " + e.getMessage();
			}
		}
		if (margin != null) {
			for (int i = 0; i < priced.size() && i < margin.each().size(); i++) {
				ItemCheck c = checks.get(priced.get(i));
				checks.set(priced.get(i), new ItemCheck(c.itemId(), c.decision(), margin.each().get(i), null, null));
			}
		}
		BigDecimal available;
		try {
			available = planning.freeFunds(userId, broker);
		} catch (TradingException e) {
			available = null;
		}
		Boolean enough = margin == null || available == null ? null : available.compareTo(margin.combined()) >= 0;
		return new CheckView(clock.instant(), checks, margin == null ? null : margin.separate(),
				margin == null ? null : margin.combined(), margin == null ? null : margin.benefit(), available, enough,
				note);
	}

	// ---------------------------------------------------------------- placing

	/**
	 * Places the items in order, each a plan of its own under every rule. Stops at the first one
	 * refused or failed; the rest are not sent. An item whose plan from an earlier placing is still
	 * waiting or open is not placed again. The same {@code clientKey} again places nothing twice.
	 */
	public PlaceView place(long userId, Set<String> roles, long basketId, String clientKey) {
		Basket basket = tx.execute(status -> {
			Basket found = owned(userId, basketId);
			found.getItems().size();
			return found;
		});
		Map<Long, PlanStatus> before = tx.execute(status -> statuses(basket.getItems()));
		List<ItemResult> results = new ArrayList<>();
		boolean stopped = false;
		for (BasketItem item : basket.getItems()) {
			if (stopped) {
				results.add(new ItemResult(item.getId(), Outcome.NOT_SENT, null, null, "Not sent: an item before it"
						+ " was not placed."));
				continue;
			}
			String key = clientKey + "-" + item.getId();
			TradePlan earlier = tx.execute(status -> plans.findByUserIdAndClientKey(userId, key).orElse(null));
			PlanStatus last = item.getPlanId() == null ? null : before.get(item.getPlanId());
			if (earlier == null && last != null && last.isActive()) {
				results.add(new ItemResult(item.getId(), Outcome.ALREADY_PLACED, portfolio.plan(userId, item.getPlanId()),
						null, "Its plan from an earlier placing is still " + label(last) + "."));
				continue;
			}
			PlanView plan;
			try {
				plan = planning.submit(userId, roles, item.getRequest().toPlan(basket.getBrokerCode(), key).toRequest(),
						key);
			} catch (TradingException e) {
				results.add(new ItemResult(item.getId(), Outcome.FAILED, null, e.getCode(), e.getMessage()));
				stopped = true;
				continue;
			}
			if (plan.status() == PlanStatus.REJECTED) {
				String why = plan.checks().stream().filter(c -> !c.passed()).map(Check::message)
						.collect(Collectors.joining(" "));
				results.add(new ItemResult(item.getId(), Outcome.REFUSED, plan, "PLAN_REJECTED", why));
				stopped = true;
				continue;
			}
			Long entry = plan.orders().stream().filter(o -> o.role() == OrderRole.ENTRY).map(OrderView::id)
					.findFirst().orElse(null);
			long itemId = item.getId();
			tx.executeWithoutResult(status -> baskets.findByIdAndUserId(basketId, userId)
					.flatMap(b -> b.getItems().stream().filter(i -> i.getId() == itemId).findFirst())
					.ifPresent(i -> {
						i.placed(plan.id(), entry, clock.instant());
						i.getBasket().touched(clock.instant());
					}));
			results.add(new ItemResult(item.getId(), earlier == null ? Outcome.PLACED : Outcome.ALREADY_PLACED, plan,
					null, null));
		}
		return new PlaceView(!stopped, results);
	}

	// ---------------------------------------------------------------- helpers

	private Basket owned(long userId, long basketId) {
		return baskets.findByIdAndUserId(basketId, userId)
				.orElseThrow(() -> new TradingException(TradingError.BASKET_NOT_FOUND, "No basket " + basketId));
	}

	/** The basket's broker on the side you are working on (none named: the side's own; the other side: 409). */
	private String broker(String brokerCode) {
		return sides.broker(sides.brokerFor(brokerCode)).code();
	}

	private void requireFreeName(long userId, String name, Long except) {
		boolean taken = baskets.findByUserIdOrderByName(userId).stream()
				.anyMatch(b -> b.getName().equalsIgnoreCase(name) && !b.getId().equals(except));
		if (taken) {
			throw new TradingException(TradingError.NAME_TAKEN, "You already have a basket called \"" + name + "\".");
		}
	}

	private static List<Long> ids(List<ItemEntry> items) {
		return items.stream().map(ItemEntry::id).toList();
	}

	private static List<BasketDtos.ItemBody> requests(List<ItemEntry> items) {
		return items.stream().map(ItemEntry::request).toList();
	}

	private Map<Long, PlanStatus> statuses(List<BasketItem> items) {
		List<Long> ids = items.stream().map(BasketItem::getPlanId).filter(java.util.Objects::nonNull).distinct()
				.toList();
		return ids.isEmpty() ? Map.of()
				: plans.findAllById(ids).stream().collect(Collectors.toMap(TradePlan::getId, TradePlan::getStatus));
	}

	private static BasketView view(Basket basket, Map<Long, PlanStatus> statuses) {
		return new BasketView(basket.getId(), basket.getName(), basket.getBrokerCode(), basket.getItems().stream()
				.map(i -> new ItemView(i.getId(), i.getPosition(), i.getRequest(), i.getPlanId(), i.getOrderId(),
						i.getPlacedAt(), i.getPlanId() == null ? null : statuses.get(i.getPlanId())))
				.toList(), basket.getCreatedAt(), basket.getUpdatedAt());
	}

	private static String label(PlanStatus status) {
		return status == PlanStatus.PENDING_ENTRY ? "waiting for its entry" : "open";
	}

	private static String brokerName(String code) {
		return BrokerProfile.name(code);
	}
}
