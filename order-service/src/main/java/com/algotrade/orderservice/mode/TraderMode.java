package com.algotrade.orderservice.mode;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** A user's paper/live switch (public.trader_modes). No row: PAPER. */
@Entity
@Table(schema = "public", name = "trader_modes")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TraderMode {

	@Id
	@Column(name = "user_id")
	private Long userId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 5)
	private TradingMode mode;

	@Version
	private long version;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	TraderMode(long userId, TradingMode mode, Instant now) {
		this.userId = userId;
		this.mode = mode;
		this.updatedAt = now;
	}

	void switchTo(TradingMode mode, Instant now) {
		this.mode = mode;
		this.updatedAt = now;
	}
}
