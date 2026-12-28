package com.algotrade.orderservice.alerts;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * A price its trader wants to hear about when the instrument crosses it, from either side. It tells once and is
 * off then, until the trader turns it on again. It places nothing.
 */
@Entity
@Table(name = "price_alerts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PriceAlert {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	/** Whose prices it is held against. */
	@Column(name = "broker_code", nullable = false, length = 20)
	private String brokerCode;

	@Column(nullable = false, length = 67)
	private String instrument;

	@Column(nullable = false, precision = 14, scale = 4)
	private BigDecimal price;

	@Column(nullable = false)
	private boolean active;

	/** Which side of {@link #price} the instrument was on when it was last seen; null: not seen yet. */
	@Column(name = "seen_below")
	private Boolean seenBelow;

	@Column(name = "triggered_at")
	private Instant triggeredAt;

	/** The last price when it was crossed. */
	@Column(name = "triggered_price", precision = 14, scale = 4)
	private BigDecimal triggeredPrice;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	private long version;

	PriceAlert(long userId, String brokerCode, String instrument, BigDecimal price, Instant now) {
		this.userId = userId;
		this.brokerCode = brokerCode;
		this.instrument = instrument;
		this.createdAt = now;
		watch(price, now);
	}

	/** Starts watching for {@code price}, from the side the next price is on. */
	void watch(BigDecimal price, Instant now) {
		this.price = price;
		this.active = true;
		this.seenBelow = null;
		this.triggeredAt = null;
		this.triggeredPrice = null;
		this.updatedAt = now;
	}

	void pause(Instant now) {
		active = false;
		updatedAt = now;
	}

	/** Whether {@code last} would change anything here: the first price it sees, or one that crosses. */
	boolean concerns(BigDecimal last) {
		int side = last.compareTo(price);
		return active && (seenBelow == null ? side != 0 : seenBelow ? side >= 0 : side <= 0);
	}

	/** Takes in the last price. @return whether it crossed: the alert has told then and is off */
	boolean sees(BigDecimal last, Instant now) {
		if (!concerns(last)) {
			return false;
		}
		updatedAt = now;
		if (seenBelow == null) {
			seenBelow = last.compareTo(price) < 0;
			return false;
		}
		active = false;
		triggeredAt = now;
		triggeredPrice = last;
		return true;
	}
}
