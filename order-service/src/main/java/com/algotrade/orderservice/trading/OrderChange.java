package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import com.algotrade.orderservice.discipline.PlanPrices;

/**
 * A change of one order's prices at the broker, tracked like an order: stored before it is sent,
 * never sent twice, and confirmed only when the broker's order book shows the new price. When it
 * is DONE the plan takes its new prices.
 */
@Entity
@Table(name = "order_changes")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrderChange {

	public enum State {
		/** Stored; being sent. */
		SENT,
		/** The broker took the request; its order book does not show the new price yet. */
		ACCEPTED,
		/** No answer: looked up, never sent again. */
		UNKNOWN,
		DONE,
		FAILED;

		public boolean isSettled() {
			return this == DONE || this == FAILED;
		}
	}

	/** A change still SENT after this was cut short (the process stopped mid-send): it is looked up. */
	static final java.time.Duration ABANDONED_AFTER = BrokerOrder.ABANDONED_AFTER;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(name = "plan_id", nullable = false)
	private long planId;

	@Column(name = "order_id", nullable = false)
	private long orderId;

	@Column(name = "client_key", nullable = false, length = 64)
	private String clientKey;

	@Column(name = "new_limit_price", precision = 14, scale = 2)
	private BigDecimal newLimitPrice;

	@Column(name = "new_trigger_price", precision = 14, scale = 2)
	private BigDecimal newTriggerPrice;

	@Column(name = "plan_entry_price", precision = 14, scale = 2)
	private BigDecimal planEntryPrice;

	@Column(name = "plan_entry_trigger", precision = 14, scale = 2)
	private BigDecimal planEntryTrigger;

	@Column(name = "plan_stop_price", precision = 14, scale = 2)
	private BigDecimal planStopPrice;

	@Column(name = "plan_target_price", precision = 14, scale = 2)
	private BigDecimal planTargetPrice;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private State state;

	@Column(length = 300)
	private String message;

	@Column(nullable = false)
	private int lookups;

	@Column(name = "next_check_at")
	private Instant nextCheckAt;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	/** A change of {@code order}, and the plan prices it brings. */
	static OrderChange of(BrokerOrder order, String clientKey, BigDecimal newLimit, BigDecimal newTrigger,
			PlanPrices plan, Instant now) {
		OrderChange change = new OrderChange();
		change.userId = order.getUserId();
		change.planId = order.getPlanId();
		change.orderId = order.getId();
		change.clientKey = clientKey;
		change.newLimitPrice = newLimit;
		change.newTriggerPrice = newTrigger;
		change.planEntryPrice = plan.entry();
		change.planEntryTrigger = plan.trigger();
		change.planStopPrice = plan.stop();
		change.planTargetPrice = plan.target();
		change.state = State.SENT;
		change.nextCheckAt = now.plus(ABANDONED_AFTER);
		change.createdAt = now;
		change.updatedAt = now;
		return change;
	}

	/** The plan's new prices once it is done (null: unchanged). */
	PlanPrices planPrices() {
		return new PlanPrices(planEntryPrice, planEntryTrigger, planStopPrice, planTargetPrice);
	}

	/** The broker's order shows these prices (null: the broker did not say). */
	boolean shownIn(BigDecimal limit, BigDecimal trigger) {
		return (newLimitPrice == null || same(newLimitPrice, limit))
				&& (newTriggerPrice == null || same(newTriggerPrice, trigger));
	}

	void accepted(Instant now) {
		state = State.ACCEPTED;
		nextCheckAt = now;
		updatedAt = now;
	}

	void unknown(String why, Instant next, Instant now) {
		state = State.UNKNOWN;
		message = cut(why);
		nextCheckAt = next;
		updatedAt = now;
	}

	void lookedUp(Instant next, Instant now) {
		lookups++;
		nextCheckAt = next;
		updatedAt = now;
	}

	void done(Instant now) {
		state = State.DONE;
		nextCheckAt = null;
		updatedAt = now;
	}

	void failed(String why, Instant now) {
		state = State.FAILED;
		message = cut(why);
		nextCheckAt = null;
		updatedAt = now;
	}

	private static boolean same(BigDecimal a, BigDecimal b) {
		return b != null && a.compareTo(b) == 0;
	}

	private static String cut(String text) {
		return text == null ? null : text.length() > 300 ? text.substring(0, 300) : text;
	}
}
