package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Instant;

import org.hibernate.annotations.Immutable;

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

/** One line of the journal: a state change of a plan or one of its orders. Never changed. */
@Entity
@Immutable
@Table(name = "order_events")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrderEvent {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(name = "plan_id", nullable = false)
	private long planId;

	@Column(name = "order_id")
	private Long orderId;

	@Column(name = "event_type", nullable = false, length = 30)
	private String type;

	@Column(nullable = false, length = 500)
	private String detail;

	@Column(nullable = false)
	private Instant at;

	/** The plan's state after this event (null: unchanged). */
	@Enumerated(EnumType.STRING)
	@Column(name = "plan_status", length = 15)
	private PlanStatus planStatus;

	/** The order's state after this event (null: unchanged, or not about an order). */
	@Enumerated(EnumType.STRING)
	@Column(name = "order_status", length = 15)
	private OrderStatus orderStatus;

	/** The fill or exit price the event carries, if any. */
	@Column(precision = 14, scale = 2)
	private BigDecimal price;

	public OrderEvent(long userId, long planId, Long orderId, String type, String detail, Instant at) {
		this(userId, planId, orderId, type, detail, null, null, null, at);
	}

	public OrderEvent(long userId, long planId, Long orderId, String type, String detail, PlanStatus planStatus,
			OrderStatus orderStatus, BigDecimal price, Instant at) {
		this.userId = userId;
		this.planId = planId;
		this.orderId = orderId;
		this.type = type;
		this.detail = detail.length() > 500 ? detail.substring(0, 500) : detail;
		this.planStatus = planStatus;
		this.orderStatus = orderStatus;
		this.price = price;
		this.at = at;
	}
}
