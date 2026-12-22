package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.time.Instant;

import com.algotrade.orderservice.broker.OrderRequest;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderType;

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

/** An order in the paper broker's own book (what a real broker's book is to its adapter). */
@Entity
@Table(name = "paper_orders")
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

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private Status status;

	@Column(name = "fill_price", precision = 14, scale = 2)
	private BigDecimal fillPrice;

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
	 * price once the trigger is crossed, so a gap past a stop loses more, as in the market; SL once the
	 * trigger is crossed, at the last price if it is no worse than the limit (a gap past it does not fill).
	 */
	BigDecimal fillPriceAt(BigDecimal last) {
		return switch (type) {
			case MARKET -> last;
			case LIMIT -> switch (side) {
				case BUY -> last.compareTo(limitPrice) <= 0 ? limitPrice : null;
				case SELL -> last.compareTo(limitPrice) >= 0 ? limitPrice : null;
			};
			case SL -> switch (side) {
				case SELL -> last.compareTo(triggerPrice) <= 0 && last.compareTo(limitPrice) >= 0 ? last : null;
				case BUY -> last.compareTo(triggerPrice) >= 0 && last.compareTo(limitPrice) <= 0 ? last : null;
			};
			case SL_M -> switch (side) {
				case SELL -> last.compareTo(triggerPrice) <= 0 ? last : null;
				case BUY -> last.compareTo(triggerPrice) >= 0 ? last : null;
			};
		};
	}

	void filled(BigDecimal price, Instant now) {
		status = Status.FILLED;
		fillPrice = price;
		updatedAt = now;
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
