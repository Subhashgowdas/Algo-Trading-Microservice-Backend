package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.security.SecureRandom;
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
import jakarta.persistence.Version;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;

/**
 * An order for a plan, from before it is sent to its final state. It is stored as PENDING_SEND
 * before the broker is called, so a crash between the call and storing the answer is found again
 * by its {@link #tag} (see {@link OrderStatus} for the allowed moves).
 */
@Entity
@Table(name = "broker_orders")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BrokerOrder {

	/** Longer than any adapter's send timeout: a send still pending after this is not in flight. */
	public static final java.time.Duration ABANDONED_AFTER = java.time.Duration.ofSeconds(30);

	private static final SecureRandom RANDOM = new SecureRandom();
	private static final String TAG_CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "plan_id", nullable = false)
	private long planId;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(name = "broker_code", nullable = false, length = 30)
	private String brokerCode;

	/** Our id at the broker (Kite's "tag": letters and digits, at most 20). */
	@Column(nullable = false, length = 20, unique = true)
	private String tag;

	@Column(nullable = false, length = 50)
	private String instrument;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private OrderRole role;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 4)
	private OrderSide side;

	@Enumerated(EnumType.STRING)
	@Column(name = "order_type", nullable = false, length = 10)
	private OrderType type;

	@Column(nullable = false)
	private int quantity;

	@Column(name = "limit_price", precision = 14, scale = 2)
	private BigDecimal limitPrice;

	@Column(name = "trigger_price", precision = 14, scale = 2)
	private BigDecimal triggerPrice;

	/** How it was placed: the broker cancels and modifies it under the same variety. */
	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private Variety variety;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private Product product;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 5)
	private Validity validity;

	@Column(name = "validity_minutes")
	private Integer validityMinutes;

	@Column(name = "disclosed_quantity")
	private Integer disclosedQuantity;

	@Column(name = "iceberg_legs")
	private Integer icebergLegs;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 15)
	private OrderStatus status;

	@Column(name = "broker_order_id", length = 40)
	private String brokerOrderId;

	@Column(name = "broker_status", length = 40)
	private String brokerStatus;

	@Column(name = "status_message", length = 300)
	private String statusMessage;

	@Column(name = "fill_price", precision = 14, scale = 2)
	private BigDecimal fillPrice;

	@Column(name = "filled_at")
	private Instant filledAt;

	/** Units filled: all of them once FILLED; fewer when the broker cancelled or rejected the rest. */
	@Column(name = "filled_quantity", nullable = false)
	private int filledQuantity;

	/** When the trigger of a stop order was reached: from then it waits at its limit. */
	@Column(name = "triggered_at")
	private Instant triggeredAt;

	@Column(name = "sent_at")
	private Instant sentAt;

	@Column(name = "cancel_requested_at")
	private Instant cancelRequestedAt;

	/** Lookups by tag so far, while the outcome is not known. */
	@Column(nullable = false)
	private int lookups;

	@Column(name = "next_lookup_at")
	private Instant nextLookupAt;

	/** Changes sent to the broker (its profile caps them: {@code BrokerProfile#maxModifications}). */
	@Column(name = "modify_count", nullable = false)
	private int modifyCount;

	/** A change of its prices is on its way (see {@link OrderChange}). */
	@Column(name = "change_requested_at")
	private Instant changeRequestedAt;

	/** The GTT that placed it, if one did: such an order has no tag at the broker and is known by its id. */
	@Column(name = "gtt_id")
	private Long gttId;

	@Version
	private long version;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	/**
	 * A new order, stored before it is sent. If it is still PENDING_SEND after
	 * {@link #ABANDONED_AFTER} (the process stopped mid-send), the reconciler looks it up by tag.
	 */
	public static BrokerOrder pending(TradePlan plan, OrderRole role, OrderSide side, OrderType type, int quantity,
			BigDecimal limitPrice, BigDecimal triggerPrice, OrderOptions options, Instant now) {
		BrokerOrder order = new BrokerOrder();
		order.planId = plan.getId();
		order.userId = plan.getUserId();
		order.brokerCode = plan.getBrokerCode();
		order.tag = newTag();
		order.instrument = plan.getInstrument();
		order.role = role;
		order.side = side;
		order.type = type;
		order.quantity = quantity;
		order.limitPrice = limitPrice;
		order.triggerPrice = triggerPrice;
		order.variety = options.variety();
		order.product = options.product();
		order.validity = options.validity();
		order.validityMinutes = options.validityMinutes();
		order.disclosedQuantity = options.disclosedQuantity();
		order.icebergLegs = options.icebergLegs();
		order.status = OrderStatus.PENDING_SEND;
		order.nextLookupAt = now.plus(ABANDONED_AFTER);
		order.createdAt = now;
		order.updatedAt = now;
		return order;
	}

	/**
	 * An order a GTT placed when it fired: already at the broker (a limit, regular, DAY), known by the
	 * broker's id. Its tag is ours only; the broker never saw it.
	 */
	public static BrokerOrder fromGtt(TradePlan plan, GttTrigger gtt, OrderRole role, BigDecimal limitPrice,
			String brokerOrderId, Instant now) {
		BrokerOrder order = pending(plan, role, gtt.getSide(), OrderType.LIMIT, gtt.getQuantity(), limitPrice,
				null, OrderOptions.regular(plan.getProduct()), now);
		order.status = OrderStatus.OPEN;
		order.brokerOrderId = brokerOrderId;
		order.brokerStatus = "OPEN";
		order.gttId = gtt.getId();
		order.sentAt = now;
		order.nextLookupAt = null;
		return order;
	}

	/** The order's variety, product, validity and extras, as the adapter needs them. */
	public OrderOptions options() {
		return new OrderOptions(variety, product, validity, validityMinutes, disclosedQuantity, icebergLegs);
	}

	/** "AT" and 12 random letters or digits: unique without asking the database, and valid as a Kite tag. */
	static String newTag() {
		StringBuilder tag = new StringBuilder("AT");
		for (int i = 0; i < 12; i++) {
			tag.append(TAG_CHARS.charAt(RANDOM.nextInt(TAG_CHARS.length())));
		}
		return tag.toString();
	}

	/**
	 * Moves to {@code next} if the lifecycle allows it.
	 *
	 * @return false, changing nothing, when the move is not allowed (a late or repeated update)
	 */
	public boolean moveTo(OrderStatus next, BigDecimal price, String brokerStatus, String message, Instant now) {
		if (!status.canMoveTo(next)) {
			return false;
		}
		status = next;
		if (next == OrderStatus.FILLED) {
			fillPrice = price;
			filledAt = now;
			filledQuantity = quantity;
		}
		if (brokerStatus != null) {
			this.brokerStatus = brokerStatus.length() > 40 ? brokerStatus.substring(0, 40) : brokerStatus;
		}
		if (message != null) {
			statusMessage = message.length() > 300 ? message.substring(0, 300) : message;
		}
		if (next != OrderStatus.PENDING_SEND && next != OrderStatus.UNKNOWN) {
			nextLookupAt = null; // the outcome is known: nothing left to look up
		}
		updatedAt = now;
		return true;
	}

	/** Part of it filled before the broker cancelled or rejected the rest. */
	public void partlyFilled(int filled, Instant now) {
		filledQuantity = filled;
		updatedAt = now;
	}

	/** @return false when its trigger was known to be reached already */
	public boolean triggered(Instant now) {
		if (triggeredAt != null) {
			return false;
		}
		triggeredAt = now;
		updatedAt = now;
		return true;
	}

	/** The send call is about to be made. */
	public void sending(Instant now) {
		sentAt = now;
		updatedAt = now;
	}

	/** The broker's id for this order, once known (it never changes). */
	public void knownAs(String brokerOrderId, Instant now) {
		if (this.brokerOrderId == null && brokerOrderId != null) {
			this.brokerOrderId = brokerOrderId;
			updatedAt = now;
		}
	}

	/** The outcome is not known yet: look it up by tag at {@code next}. */
	public void lookupAt(Instant next, Instant now) {
		nextLookupAt = next;
		updatedAt = now;
	}

	public void lookedUp(Instant now) {
		lookups++;
		updatedAt = now;
	}

	/** A change of its prices is being sent. */
	public void changeRequested(Instant now) {
		changeRequestedAt = now;
		updatedAt = now;
	}

	/** The change reached the broker, or may have: it counts toward the broker's limit. */
	public void modifySent(Instant now) {
		modifyCount++;
		updatedAt = now;
	}

	/** The broker shows the new prices. */
	public void repriced(BigDecimal limit, BigDecimal trigger, Instant now) {
		if (limit != null) {
			limitPrice = limit;
		}
		if (trigger != null) {
			triggerPrice = trigger;
		}
		changeRequestedAt = null;
		updatedAt = now;
	}

	/** The change did not apply: the order keeps its prices. */
	public void changeSettled(Instant now) {
		changeRequestedAt = null;
		updatedAt = now;
	}

	public void cancelRequested(Instant now) {
		if (cancelRequestedAt == null) {
			cancelRequestedAt = now;
			updatedAt = now;
		}
	}

	/** The broker still shows it open after our cancel: the cancel is sent again (safe: cancels repeat harmlessly). */
	public void cancelRequestedAgain(Instant now) {
		cancelRequestedAt = now;
		updatedAt = now;
	}
}
