package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.orderservice.discipline.Side;

/**
 * The bound side's journal for a service that follows it (notification-service): each reader keeps how
 * far it has read, so nothing is missed while it is down and nothing here waits for it.
 */
@Service
public class JournalFeed {

	static final int PAGE = 200;
	/** A line this young may still have an earlier one being committed: it is given at the next reading. */
	static final Duration SETTLED = Duration.ofSeconds(5);

	/** A journal line with what its plan is about. {@code price}: the fill or exit price it carries, if any. */
	public record Line(long id, long userId, long planId, Long orderId, String type, String detail, Instant at,
			BigDecimal price, String brokerCode, String instrument, Side side, int quantity) {}

	/** @param next ask with this next time */
	public record Page(List<Line> lines, long next) {}

	private final OrderEventRepository events;
	private final TradePlanRepository plans;
	private final Clock clock;

	JournalFeed(OrderEventRepository events, TradePlanRepository plans, Clock clock) {
		this.events = events;
		this.plans = plans;
		this.clock = clock;
	}

	/** @param after the last {@link Page#next}; null: start from now, with no lines */
	@Transactional(readOnly = true)
	public Page after(Long after, Set<JournalEvent> types) {
		long from = after == null ? 0 : after;
		long end = Math.max(from, events.lastId(clock.instant().minus(SETTLED)));
		if (after == null || end == from || types.isEmpty()) {
			return new Page(List.of(), end);
		}
		List<OrderEvent> found = events.findByIdGreaterThanAndIdLessThanEqualAndTypeInOrderById(from, end,
				types.stream().map(JournalEvent::name).collect(Collectors.toSet()), Limit.of(PAGE));
		Map<Long, TradePlan> about = plans.findAllById(found.stream().map(OrderEvent::getPlanId).collect(Collectors.toSet()))
				.stream().collect(Collectors.toMap(TradePlan::getId, Function.identity()));
		return new Page(found.stream().filter(e -> about.containsKey(e.getPlanId())).map(e -> line(e, about.get(e.getPlanId())))
				.toList(), found.size() == PAGE ? found.getLast().getId() : end);
	}

	private static Line line(OrderEvent e, TradePlan plan) {
		return new Line(e.getId(), e.getUserId(), e.getPlanId(), e.getOrderId(), e.getType(), e.getDetail(), e.getAt(),
				e.getPrice(), plan.getBrokerCode(), plan.getInstrument(), plan.getSide(), plan.getQuantity());
	}
}
