package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Rebuilds a plan and its orders from the journal alone. Each event carries the state its plan or
 * order moved to, so the last one wins; replaying must give exactly what the tables hold. A
 * difference means a change was made without its journal line, or the other way round.
 */
public final class JournalReplay {

	private JournalReplay() {}

	/**
	 * @param planStatus  the plan's state after the last event that set it (null: none did)
	 * @param orders      each order's state after its last event, in the order they appeared
	 * @param entryPrice  the price of the latest POSITION_OPENED
	 * @param exitPrice   the price of the latest POSITION_CLOSED
	 */
	public record Replayed(PlanStatus planStatus, Map<Long, OrderStatus> orders, BigDecimal entryPrice,
			BigDecimal exitPrice) {}

	public static Replayed replay(List<OrderEvent> events) {
		PlanStatus plan = null;
		Map<Long, OrderStatus> orders = new LinkedHashMap<>();
		BigDecimal entry = null;
		BigDecimal exit = null;
		for (OrderEvent e : events) {
			if (e.getPlanStatus() != null) {
				plan = e.getPlanStatus();
			}
			if (e.getOrderId() != null && e.getOrderStatus() != null) {
				orders.put(e.getOrderId(), e.getOrderStatus());
			}
			if (JournalEvent.POSITION_OPENED.name().equals(e.getType())) {
				entry = e.getPrice();
			}
			if (JournalEvent.POSITION_CLOSED.name().equals(e.getType())) {
				exit = e.getPrice();
			}
		}
		return new Replayed(plan, orders, entry, exit);
	}

	/** Differences between the replay and the stored plan and orders; empty when they agree. */
	public static List<String> differences(Replayed replayed, TradePlan plan, List<BrokerOrder> orders) {
		List<String> problems = new ArrayList<>();
		if (replayed.planStatus() != plan.getStatus()) {
			problems.add("plan " + plan.getId() + ": journal says " + replayed.planStatus() + ", table says " + plan.getStatus());
		}
		if (!same(replayed.entryPrice(), plan.getEntryFillPrice())) {
			problems.add("plan " + plan.getId() + " entry price: journal " + replayed.entryPrice() + ", table "
					+ plan.getEntryFillPrice());
		}
		if (!same(replayed.exitPrice(), plan.getExitPrice())) {
			problems.add("plan " + plan.getId() + " exit price: journal " + replayed.exitPrice() + ", table "
					+ plan.getExitPrice());
		}
		for (BrokerOrder order : orders) {
			OrderStatus journalled = replayed.orders().get(order.getId());
			if (journalled != order.getStatus()) {
				problems.add("order " + order.getId() + " (" + order.getRole() + "): journal says " + journalled
						+ ", table says " + order.getStatus());
			}
		}
		if (replayed.orders().size() != orders.size()) {
			problems.add("journal has " + replayed.orders().size() + " orders, table has " + orders.size());
		}
		return problems;
	}

	private static boolean same(BigDecimal a, BigDecimal b) {
		return a == null ? b == null : b != null && a.compareTo(b) == 0;
	}
}
