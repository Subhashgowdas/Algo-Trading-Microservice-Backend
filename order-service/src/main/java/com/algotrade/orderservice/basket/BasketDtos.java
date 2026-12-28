package com.algotrade.orderservice.basket;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.trading.PlanStatus;
import com.algotrade.orderservice.trading.TradingDtos.PlanBody;
import com.algotrade.orderservice.trading.TradingDtos.PlanView;

/** Baskets over HTTP (/api/trading/baskets). */
public final class BasketDtos {

	private BasketDtos() {}

	/** The most items a basket holds, and the most baskets a trader keeps. */
	public static final int MAX_ITEMS = 20;
	public static final int MAX_BASKETS = 50;

	/** One plan of a basket: a ticket, as for a single plan, without the broker (the basket's). */
	public record ItemBody(
			@NotBlank @Size(max = 50) String instrument,
			@NotNull Side side,
			@NotNull EntryType entryType,
			@Positive @Digits(integer = 12, fraction = 2) BigDecimal entryPrice,
			@Positive @Digits(integer = 12, fraction = 2) BigDecimal entryTrigger,
			@NotNull @Positive @Digits(integer = 12, fraction = 2) BigDecimal stopPrice,
			@NotNull @Positive @Digits(integer = 12, fraction = 2) BigDecimal targetPrice,
			@Min(1) @Max(10_000_000) Integer quantity,
			Product product,
			Variety variety,
			Validity validity,
			@Min(1) @Max(375) Integer validityMinutes,
			@Min(2) @Max(50) Integer icebergLegs) {

		PlanBody toPlan(String brokerCode, String clientKey) {
			return new PlanBody(brokerCode, instrument, side, entryType, entryPrice, entryTrigger, stopPrice, targetPrice,
					quantity, clientKey, product, variety, validity, validityMinutes, icebergLegs);
		}
	}

	/**
	 * A basket saved whole: its name, its broker, and its items in order. An item sent with the
	 * {@code id} it has keeps its link to the plan it placed.
	 */
	public record BasketBody(
			@NotBlank @Size(max = 60) String name,
			@Size(max = 30) String brokerCode,
			@NotNull @Size(max = MAX_ITEMS) List<@Valid @NotNull ItemEntry> items) {}

	/** An item as saved: its ticket, and its id when it already exists. */
	public record ItemEntry(Long id, @Valid @NotNull ItemBody request) {}

	/** Placing every item of a basket, in order. The same key again places nothing twice. */
	public record PlaceBody(
			@NotNull @Pattern(regexp = "[A-Za-z0-9_-]{8,40}", message = "8 to 40 letters, digits, - or _") String clientKey) {}

	/**
	 * @param planStatus the placed plan's status now (null: never placed)
	 */
	public record ItemView(long id, int position, ItemBody request, Long planId, Long orderId, Instant placedAt,
			PlanStatus planStatus) {}

	public record BasketView(long id, String name, String brokerCode, List<ItemView> items, Instant createdAt,
			Instant updatedAt) {}

	/**
	 * One item checked alone, as the engine would decide it now.
	 *
	 * @param margin its own margin (null: refused, or no margin known)
	 * @param error  why it could not be checked (null: it was)
	 */
	public record ItemCheck(long itemId, Decision decision, BigDecimal margin, String errorCode, String error) {}

	/**
	 * The basket checked: each item alone, and the margin of those the engine would take, together.
	 *
	 * @param separate  their margins added up (paper: each entry's full value)
	 * @param combined  what the broker blocks for them together (lower when they hedge)
	 * @param available money free at the broker (paper: the account's cash)
	 * @param enough    whether {@code available} covers {@code combined} (null: either unknown)
	 * @param note      what the figures mean, or why the margin is missing
	 */
	public record CheckView(Instant asOf, List<ItemCheck> items, BigDecimal separate, BigDecimal combined,
			BigDecimal benefit, BigDecimal available, Boolean enough, String note) {}

	/** What happened to an item when the basket was placed. */
	public enum Outcome {
		/** Accepted by the engine and sent (or waiting at the broker as a GTT). */
		PLACED,
		/** Placed earlier with the same key: nothing sent again. */
		ALREADY_PLACED,
		/** The engine refused it (its checks say why); nothing was sent. */
		REFUSED,
		/** It could not be decided or sent (the code says why). */
		FAILED,
		/** Not tried: an earlier item was refused or failed. */
		NOT_SENT
	}

	public record ItemResult(long itemId, Outcome outcome, PlanView plan, String code, String message) {}

	/** @param complete every item was placed */
	public record PlaceView(boolean complete, List<ItemResult> results) {}
}
