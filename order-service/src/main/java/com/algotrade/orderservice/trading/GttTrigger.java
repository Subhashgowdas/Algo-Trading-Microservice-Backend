package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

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

import com.algotrade.orderservice.broker.model.GttRequest;
import com.algotrade.orderservice.broker.model.Product;

/**
 * A GTT a plan keeps at the broker: its entry (one trigger, a limit order when it fires), or the
 * position's stop and target (PROTECT: two legs, OCO). Stored before it is sent, like an order; a
 * GTT has no tag, so after a send with no answer it is found by what it is.
 */
@Entity
@Table(name = "gtt_triggers")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GttTrigger {

	public enum Role {
		ENTRY, PROTECT
	}

	/**
	 * PENDING_SEND, then ACTIVE (at the broker), or UNKNOWN (no answer; looked for) or FAILED (refused,
	 * or never arrived). From ACTIVE: TRIGGERED (it fired and placed its order), DELETED (by us) or
	 * ENDED (gone without firing: expired, cancelled, rejected, disabled, or deleted at the broker).
	 */
	public enum State {
		PENDING_SEND, UNKNOWN, ACTIVE, TRIGGERED, DELETED, ENDED, FAILED;

		/** At the broker, or possibly so: a position or entry still depends on it. */
		public boolean isLive() {
			return this == PENDING_SEND || this == UNKNOWN || this == ACTIVE;
		}
	}

	/** Which order a GTT placed. */
	public enum Leg {
		ENTRY, STOP, TARGET
	}

	private static final String ACTIVE = "active";
	private static final String UNCLEAR = "unclear";
	private static final String UNCLEAR_TOLD = "unclear: check it";

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(name = "plan_id", nullable = false)
	private long planId;

	@Column(name = "broker_code", nullable = false, length = 30)
	private String brokerCode;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private Role role;

	@Column(nullable = false, length = 60)
	private String instrument;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 4)
	private OrderSide side;

	@Column(nullable = false)
	private int quantity;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private Product product;

	/** ENTRY: the entry; PROTECT: the stop. */
	@Column(name = "trigger_price", nullable = false, precision = 14, scale = 4)
	private BigDecimal triggerPrice;

	@Column(name = "limit_price", nullable = false, precision = 14, scale = 4)
	private BigDecimal limitPrice;

	@Column(name = "target_trigger", precision = 14, scale = 4)
	private BigDecimal targetTrigger;

	@Column(name = "target_limit", precision = 14, scale = 4)
	private BigDecimal targetLimit;

	@Column(name = "last_price", nullable = false, precision = 14, scale = 4)
	private BigDecimal lastPrice;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 16)
	private State state;

	@Column(name = "broker_gtt_id", length = 30)
	private String brokerGttId;

	@Column(name = "broker_status", length = 20)
	private String brokerStatus;

	@Column(length = 300)
	private String message;

	@Enumerated(EnumType.STRING)
	@Column(name = "fired_leg", length = 10)
	private Leg firedLeg;

	@Column(nullable = false)
	private int lookups;

	@Column(name = "next_check_at")
	private Instant nextCheckAt;

	@Column(name = "sent_at")
	private Instant sentAt;

	@Column(name = "delete_requested_at")
	private Instant deleteRequestedAt;

	@Version
	private long version;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	/** A plan's entry as a GTT: when the price reaches the entry, a limit order at the entry price. */
	public static GttTrigger entry(TradePlan plan, BigDecimal lastPrice, Instant now) {
		GttTrigger gtt = base(plan, Role.ENTRY, plan.entrySide(), lastPrice, now);
		gtt.triggerPrice = plan.getEntryPrice();
		gtt.limitPrice = plan.getEntryPrice();
		return gtt;
	}

	/**
	 * The position's stop and target as one two-leg GTT. GTT legs are limit orders, so the stop's
	 * limit is set {@code stopLimitPercent} beyond the stop (rounded away from the market to the
	 * tick), to fill in a fast move; the target's limit is the target.
	 *
	 * @param quantity the units of the position still open
	 */
	public static GttTrigger protect(TradePlan plan, int quantity, BigDecimal lastPrice, BigDecimal stopLimitPercent,
			Instant now) {
		OrderSide closing = plan.entrySide().opposite();
		GttTrigger gtt = base(plan, Role.PROTECT, closing, lastPrice, now);
		gtt.quantity = quantity;
		gtt.triggerPrice = plan.getStopPrice();
		gtt.limitPrice = ProtectedPrice.beyond(plan.getStopPrice(), closing, stopLimitPercent, plan.getTickSize());
		gtt.targetTrigger = plan.getTargetPrice();
		gtt.targetLimit = plan.getTargetPrice();
		return gtt;
	}

	private static GttTrigger base(TradePlan plan, Role role, OrderSide side, BigDecimal lastPrice, Instant now) {
		GttTrigger gtt = new GttTrigger();
		gtt.userId = plan.getUserId();
		gtt.planId = plan.getId();
		gtt.brokerCode = plan.getBrokerCode();
		gtt.role = role;
		gtt.instrument = plan.getInstrument();
		gtt.side = side;
		gtt.quantity = plan.getQuantity();
		gtt.product = plan.getProduct();
		gtt.lastPrice = lastPrice;
		gtt.state = State.PENDING_SEND;
		gtt.nextCheckAt = now.plus(BrokerOrder.ABANDONED_AFTER); // still unsent then: the process stopped mid-send
		gtt.createdAt = now;
		gtt.updatedAt = now;
		return gtt;
	}

	/** What the broker is sent: the legs in rising order of trigger. */
	public GttRequest request() {
		GttRequest.Leg first = new GttRequest.Leg(triggerPrice, side, quantity, product, limitPrice);
		if (role == Role.ENTRY) {
			return new GttRequest(userId, instrument, lastPrice, List.of(first));
		}
		GttRequest.Leg target = new GttRequest.Leg(targetTrigger, side, quantity, product, targetLimit);
		return new GttRequest(userId, instrument, lastPrice,
				triggerPrice.compareTo(targetTrigger) < 0 ? List.of(first, target) : List.of(target, first));
	}

	/** Which order the leg at {@code index} of {@link #request()} places. */
	public Leg legAt(int index) {
		if (role == Role.ENTRY) {
			return Leg.ENTRY;
		}
		boolean stopFirst = triggerPrice.compareTo(targetTrigger) < 0;
		return (index == 0) == stopFirst ? Leg.STOP : Leg.TARGET;
	}

	/** The limit of the order a leg places. */
	public BigDecimal limitOf(Leg leg) {
		return leg == Leg.TARGET ? targetLimit : limitPrice;
	}

	// ---------------------------------------------------------------- moves

	void sending(Instant now) {
		sentAt = now;
		updatedAt = now;
	}

	void active(String brokerGttId, Instant nextCheck, Instant now) {
		this.brokerGttId = brokerGttId;
		state = State.ACTIVE;
		brokerStatus = ACTIVE;
		nextCheckAt = nextCheck;
		updatedAt = now;
	}

	void unknown(String why, Instant nextCheck, Instant now) {
		state = State.UNKNOWN;
		message = shorten(why);
		nextCheckAt = nextCheck;
		updatedAt = now;
	}

	void lookedFor(Instant nextCheck, Instant now) {
		lookups++;
		if (nextCheck != null) {
			nextCheckAt = nextCheck;
		}
		updatedAt = now;
	}

	void checkAgainAt(Instant nextCheck, Instant now) {
		nextCheckAt = nextCheck;
		updatedAt = now;
	}

	/**
	 * The broker cannot say how it ended.
	 *
	 * @return true the second time in a row, and only then: once may be the broker being slow
	 */
	boolean unclear(Instant nextCheck, Instant now) {
		boolean again = UNCLEAR.equals(brokerStatus);
		brokerStatus = again || UNCLEAR_TOLD.equals(brokerStatus) ? UNCLEAR_TOLD : UNCLEAR;
		checkAgainAt(nextCheck, now);
		return again;
	}

	/** The broker shows it waiting for its price. */
	void waiting(Instant nextCheck, Instant now) {
		brokerStatus = ACTIVE;
		checkAgainAt(nextCheck, now);
	}

	void triggered(Leg leg, String brokerStatus, Instant now) {
		state = State.TRIGGERED;
		firedLeg = leg;
		this.brokerStatus = brokerStatus;
		nextCheckAt = null;
		updatedAt = now;
	}

	void deleted(Instant now) {
		state = State.DELETED;
		brokerStatus = "deleted";
		nextCheckAt = null;
		updatedAt = now;
	}

	void ended(String brokerStatus, String why, Instant now) {
		state = State.ENDED;
		this.brokerStatus = brokerStatus;
		message = shorten(why);
		nextCheckAt = null;
		updatedAt = now;
	}

	void failed(String why, Instant now) {
		state = State.FAILED;
		message = shorten(why);
		nextCheckAt = null;
		updatedAt = now;
	}

	void deleteRequested(Instant now) {
		if (deleteRequestedAt == null) {
			deleteRequestedAt = now;
			updatedAt = now;
		}
	}

	/** New prices, as the broker now holds them. */
	void repriced(BigDecimal trigger, BigDecimal limit, BigDecimal targetTrigger, BigDecimal targetLimit,
			BigDecimal lastPrice, Instant now) {
		this.triggerPrice = trigger;
		this.limitPrice = limit;
		this.targetTrigger = targetTrigger;
		this.targetLimit = targetLimit;
		this.lastPrice = lastPrice;
		updatedAt = now;
	}

	/** The same GTT with other prices (for a change); not stored. */
	GttRequest requestWith(BigDecimal trigger, BigDecimal limit, BigDecimal targetTrigger, BigDecimal targetLimit,
			BigDecimal lastPrice) {
		GttTrigger copy = new GttTrigger();
		copy.userId = userId;
		copy.role = role;
		copy.instrument = instrument;
		copy.side = side;
		copy.quantity = quantity;
		copy.product = product;
		copy.triggerPrice = trigger;
		copy.limitPrice = limit;
		copy.targetTrigger = targetTrigger;
		copy.targetLimit = targetLimit;
		copy.lastPrice = lastPrice;
		return copy.request();
	}

	private static String shorten(String text) {
		return text == null || text.length() <= 300 ? text : text.substring(0, 299) + "…";
	}
}
