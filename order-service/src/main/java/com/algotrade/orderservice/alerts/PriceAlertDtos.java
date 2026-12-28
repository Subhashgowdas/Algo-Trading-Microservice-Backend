package com.algotrade.orderservice.alerts;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** Requests and answers of {@link PriceAlertController} and of the service that writes the emails. */
public final class PriceAlertDtos {

	private PriceAlertDtos() {}

	/** @param brokerCode null: the side's own (PAPER on paper) */
	public record NewAlert(String brokerCode, @NotBlank @Size(max = 67) String instrument,
			@NotNull @Positive @Digits(integer = 10, fraction = 4) BigDecimal price) {}

	/** What is null stays as it is; a new price, and turning it on, start it watching again. */
	public record AlertChange(@Positive @Digits(integer = 10, fraction = 4) BigDecimal price, Boolean active) {}

	/** @param triggeredAt when it told, while it is off since; null: it is on, or its trader turned it off */
	public record PriceAlertView(long id, String brokerCode, String instrument, BigDecimal price, boolean active,
			Instant triggeredAt, BigDecimal triggeredPrice, Instant createdAt) {

		static PriceAlertView of(PriceAlert alert) {
			return new PriceAlertView(alert.getId(), alert.getBrokerCode(), alert.getInstrument(), alert.getPrice(),
					alert.isActive(), alert.getTriggeredAt(), alert.getTriggeredPrice(), alert.getCreatedAt());
		}
	}

	/** An alert that told its trader. @param rising crossed from below */
	public record Told(long id, long userId, long alertId, String brokerCode, String instrument, BigDecimal price,
			BigDecimal lastPrice, boolean rising, Instant at) {

		static Told of(PriceAlertEvent event) {
			return new Told(event.getId(), event.getUserId(), event.getAlertId(), event.getBrokerCode(), event.getInstrument(),
					event.getPrice(), event.getLastPrice(), event.isRising(), event.getAt());
		}
	}

	/** @param next ask with this next time */
	public record ToldPage(List<Told> lines, long next) {}
}
