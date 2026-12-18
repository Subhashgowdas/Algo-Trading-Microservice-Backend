package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.DisciplineStatus;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Side;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** Bodies of the trading and paper APIs. Prices in rupees, at most 2 decimals. */
public final class TradingDtos {

	private TradingDtos() {}

	/**
	 * A trade plan. {@code brokerCode}: PAPER (the default) until live brokers are connected.
	 * {@code quantity}: leave out to let the discipline engine size the trade. {@code clientKey}: made
	 * by the client when the ticket opens; sending the same key again returns the first plan instead
	 * of placing a second one.
	 */
	public record PlanBody(
			@Size(max = 30) String brokerCode,
			@NotBlank @Size(max = 50) String instrument,
			@NotNull Side side,
			@NotNull EntryType entryType,
			@Positive @Digits(integer = 12, fraction = 2) BigDecimal entryPrice,
			@NotNull @Positive @Digits(integer = 12, fraction = 2) BigDecimal stopPrice,
			@NotNull @Positive @Digits(integer = 12, fraction = 2) BigDecimal targetPrice,
			@Min(1) @Max(10_000_000) Integer quantity,
			@Size(max = 500) String reason,
			@Pattern(regexp = "[A-Za-z0-9_-]{8,64}", message = "8 to 64 letters, digits, - or _") String clientKey) {

		PlanRequest toRequest() {
			String broker = brokerCode == null || brokerCode.isBlank() ? TradingService.PAPER
					: brokerCode.trim().toUpperCase(Locale.ROOT);
			return new PlanRequest(broker, Instruments.normalize(instrument), side, entryType,
					entryType == EntryType.LIMIT ? entryPrice : null, stopPrice, targetPrice, quantity, reason);
		}
	}

	/**
	 * An order. {@code status} UNKNOWN: the broker did not answer and it is being checked by
	 * {@code tag}; PENDING_SEND: being sent. {@code cancelRequested}: a cancel is on its way.
	 */
	public record OrderView(long id, OrderRole role, OrderSide side, OrderType type, int quantity,
			BigDecimal limitPrice, BigDecimal triggerPrice, OrderStatus status, BigDecimal fillPrice, Instant filledAt,
			String tag, String brokerOrderId, String statusMessage, boolean cancelRequested) {

		static OrderView of(BrokerOrder o) {
			return new OrderView(o.getId(), o.getRole(), o.getSide(), o.getType(), o.getQuantity(), o.getLimitPrice(),
					o.getTriggerPrice(), o.getStatus(), o.getFillPrice(), o.getFilledAt(), o.getTag(),
					o.getBrokerOrderId(), o.getStatusMessage(), o.getCancelRequestedAt() != null);
		}
	}

	/** A plan with the engine's checks and its orders. */
	public record PlanView(long id, String brokerCode, String instrument, Side side, EntryType entryType,
			BigDecimal entryPrice, BigDecimal stopPrice, BigDecimal targetPrice, int quantity, BigDecimal riskAmount,
			String reason, PlanStatus status, BigDecimal entryFillPrice, Instant entryFilledAt, BigDecimal exitPrice,
			ExitReason exitReason, Instant closedAt, BigDecimal realizedPnl, Instant createdAt, List<Check> checks,
			List<OrderView> orders, String statusMessage, boolean exitRequested) {

		static PlanView of(TradePlan p, List<BrokerOrder> orders) {
			return new PlanView(p.getId(), p.getBrokerCode(), p.getInstrument(), p.getSide(), p.getEntryType(),
					p.getEntryPrice(), p.getStopPrice(), p.getTargetPrice(), p.getQuantity(), p.getRiskAmount(),
					p.getReason(), p.getStatus(), p.getEntryFillPrice(), p.getEntryFilledAt(), p.getExitPrice(),
					p.getExitReason(), p.getClosedAt(), p.getRealizedPnl(), p.getCreatedAt(),
					p.getChecks().stream().map(PlanCheck::toCheck).toList(),
					orders.stream().map(OrderView::of).toList(), p.getStatusMessage(), p.isExitRequested());
		}
	}

	/** A journal line, with the state its plan or order moved to. */
	public record EventView(long id, Long orderId, String type, String detail, Instant at, PlanStatus planStatus,
			OrderStatus orderStatus, BigDecimal price) {

		static EventView of(OrderEvent e) {
			return new EventView(e.getId(), e.getOrderId(), e.getType(), e.getDetail(), e.getAt(), e.getPlanStatus(),
					e.getOrderStatus(), e.getPrice());
		}
	}

	/** The journal replayed against the tables: {@code consistent} when they agree. */
	public record JournalCheck(boolean consistent, PlanStatus replayedStatus, List<String> differences) {}

	/** Turning a kill switch on: why (shown back to whoever is stopped). */
	public record KillSwitchBody(@Size(max = 300) String reason) {}

	/** {@code capital}: free cash plus the money in open positions. */
	public record AccountView(BigDecimal startingCapital, BigDecimal cash, BigDecimal capital) {}

	public record StatusView(DisciplineStatus discipline, AccountView account,
			com.algotrade.orderservice.killswitch.KillSwitchView killSwitch) {}

	public record PriceItem(@NotBlank @Size(max = 50) String instrument,
			@NotNull @Positive @Digits(integer = 12, fraction = 2) BigDecimal price) {}

	public record PricesBody(@NotEmpty @Size(max = 50) List<@Valid PriceItem> prices) {}

	public record ResetBody(@NotNull @DecimalMin("10000") @DecimalMax("1000000000") BigDecimal startingCapital) {}

	/** Which plans: OPEN (waiting or open), TODAY (created or closed today, and all active), RECENT (last 50). */
	public enum PlanList {
		OPEN, TODAY, RECENT
	}
}
