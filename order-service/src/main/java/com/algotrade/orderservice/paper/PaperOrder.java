package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.math.RoundingMode;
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

import com.algotrade.orderservice.broker.model.OrderRequest;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderType;

/** An order in the paper broker's own book (what a real broker's book is to its adapter). */
@Entity
@Table(schema = "paper", name = "paper_orders")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PaperOrder {

	public enum Status {
		OPEN, FILLED, CANCELLED, REJECTED
	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(nullable = false, length = 20, unique = true)
	private String tag;

	@Column(nullable = false, length = 50)
	private String instrument;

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

	/** An SL order whose trigger was reached: it stands in the book as a limit order from then on. */
	@Column(nullable = false)
	private boolean triggered;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private Status status;

	@Column(name = "fill_price", precision = 14, scale = 2)
	private BigDecimal fillPrice;

	/** The last price it filled on; the fill is worse by the trader's paper slippage (null: before slippage was kept). */
	@Column(name = "market_price", precision = 14, scale = 2)
	private BigDecimal marketPrice;

	@Column(length = 300)
	private String message;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	static PaperOrder of(OrderRequest request, Instant now) {
		PaperOrder order = new PaperOrder();
		order.userId = request.userId();
		order.tag = request.tag();
		order.instrument = request.instrument();
		order.side = request.side();
		order.type = request.type();
		order.quantity = request.quantity();
		order.limitPrice = request.limitPrice();
		order.triggerPrice = request.triggerPrice();
		order.status = Status.OPEN;
		order.createdAt = now;
		order.updatedAt = now;
		return order;
	}

	/** The broker's id for it: "P" and the row id. */
	public String brokerOrderId() {
		return "P" + id;
	}

	/**
	 * The price this order fills at if the last price is {@code last}, or null if it does not fill:
	 * MARKET at the last price; LIMIT at its limit once reached (never better); SL_M at the last
	 * price once the trigger is crossed, so a gap past a stop loses more, as in the market; SL when the
	 * trigger is crossed, at the last price if it is no worse than the limit: a gap past the limit leaves it
	 * waiting there as a LIMIT order.
	 */
	BigDecimal fillPriceAt(BigDecimal last) {
		return switch (type) {
			case MARKET -> last;
			case LIMIT -> reachesLimit(last) ? limitPrice : null;
			case SL -> triggered ? reachesLimit(last) ? limitPrice : null
					: crossesTrigger(last) && reachesLimit(last) ? last : null;
			case SL_M -> crossesTrigger(last) ? last : null;
		};
	}

	private boolean reachesLimit(BigDecimal last) {
		return side == OrderSide.BUY ? last.compareTo(limitPrice) <= 0 : last.compareTo(limitPrice) >= 0;
	}

	private boolean crossesTrigger(BigDecimal last) {
		return side == OrderSide.BUY ? last.compareTo(triggerPrice) >= 0 : last.compareTo(triggerPrice) <= 0;
	}

	/**
	 * Fills it if the last price reaches it (see {@link #fillPriceAt}). A MARKET or SL_M fill is
	 * {@code slippagePercent} worse than the price (a buy higher, a sell lower, to the paisa), as a
	 * market order meets the price a little away; a LIMIT fill is at its limit, as at an exchange. An SL order
	 * whose trigger is crossed but whose limit is not reached is {@link #isTriggered() triggered}.
	 *
	 * @return whether it filled or was triggered: there is something to report
	 */
	boolean fillOn(BigDecimal last, BigDecimal slippagePercent, Instant now) {
		BigDecimal at = fillPriceAt(last);
		if (at == null) {
			if (type != OrderType.SL || triggered || !crossesTrigger(last)) {
				return false;
			}
			triggered = true;
			updatedAt = now;
			return true;
		}
		if ((type == OrderType.MARKET || type == OrderType.SL_M) && slippagePercent != null && slippagePercent.signum() > 0) {
			BigDecimal move = at.multiply(slippagePercent).divide(BigDecimal.valueOf(100));
			at = side == OrderSide.BUY ? at.add(move).setScale(2, RoundingMode.CEILING)
					: at.subtract(move).setScale(2, RoundingMode.FLOOR);
		}
		status = Status.FILLED;
		fillPrice = at;
		marketPrice = last;
		updatedAt = now;
		return true;
	}

	/** New prices for an open order (a change, as at a broker). */
	void repriced(BigDecimal limit, BigDecimal trigger, Instant now) {
		if (limit != null) {
			limitPrice = limit;
		}
		if (trigger != null) {
			triggerPrice = trigger;
		}
		updatedAt = now;
	}

	void cancelled(Instant now) {
		status = Status.CANCELLED;
		updatedAt = now;
	}

	void rejected(String why, Instant now) {
		status = Status.REJECTED;
		message = why;
		updatedAt = now;
	}
}
