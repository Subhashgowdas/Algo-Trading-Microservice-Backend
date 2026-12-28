package com.algotrade.orderservice.alerts;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** A price alert that told its trader, as it was then: never changed, and kept when the alert is deleted. */
@Entity
@Table(name = "price_alert_events")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PriceAlertEvent {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "alert_id", nullable = false)
	private long alertId;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(name = "broker_code", nullable = false, length = 20)
	private String brokerCode;

	@Column(nullable = false, length = 67)
	private String instrument;

	/** The alert's price. */
	@Column(nullable = false, precision = 14, scale = 4)
	private BigDecimal price;

	@Column(name = "last_price", nullable = false, precision = 14, scale = 4)
	private BigDecimal lastPrice;

	/** Crossed from below. */
	@Column(nullable = false)
	private boolean rising;

	@Column(nullable = false)
	private Instant at;

	PriceAlertEvent(PriceAlert alert) {
		this.alertId = alert.getId();
		this.userId = alert.getUserId();
		this.brokerCode = alert.getBrokerCode();
		this.instrument = alert.getInstrument();
		this.price = alert.getPrice();
		this.lastPrice = alert.getTriggeredPrice();
		this.rising = alert.getSeenBelow();
		this.at = alert.getTriggeredAt();
	}
}
