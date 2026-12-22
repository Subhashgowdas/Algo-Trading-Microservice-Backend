package com.algotrade.orderservice.basket;

import java.time.Instant;

import org.hibernate.annotations.ColumnTransformer;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** One plan of a basket: its ticket, and once placed, the plan it made and that plan's entry order. */
@Entity
@Table(name = "basket_items")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BasketItem {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "basket_id", nullable = false)
	private Basket basket;

	@Column(nullable = false)
	private int position;

	@Convert(converter = ItemJson.class)
	@Column(nullable = false, columnDefinition = "jsonb")
	@ColumnTransformer(write = "?::jsonb")
	private BasketDtos.ItemBody request;

	@Column(name = "plan_id")
	private Long planId;

	/** The plan's entry order (null for a GTT entry until it fires, or a plan the engine refused). */
	@Column(name = "order_id")
	private Long orderId;

	@Column(name = "placed_at")
	private Instant placedAt;

	BasketItem(Basket basket) {
		this.basket = basket;
	}

	void set(int position, BasketDtos.ItemBody request) {
		this.position = position;
		this.request = request;
	}

	public void placed(long planId, Long orderId, Instant now) {
		this.planId = planId;
		this.orderId = orderId;
		this.placedAt = now;
	}
}
