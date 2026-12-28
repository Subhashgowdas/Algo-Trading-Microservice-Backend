package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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

import com.algotrade.orderservice.broker.model.BrokerHolding;
import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.DisciplineStatus;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanPrices;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.killswitch.KillSwitchView;

/** Bodies of the trading and paper APIs. Prices in rupees, at most 2 decimals. */
public final class TradingDtos {

	private TradingDtos() {}

	/**
	 * A trade plan. {@code brokerCode}: PAPER (the default) until live brokers are connected.
	 * {@code entryPrice}: the limit of a LIMIT or SL entry; {@code entryTrigger}: the trigger of an SL or SL_M one.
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
			@Positive @Digits(integer = 12, fraction = 2) BigDecimal entryTrigger,
			@NotNull @Positive @Digits(integer = 12, fraction = 2) BigDecimal stopPrice,
			@NotNull @Positive @Digits(integer = 12, fraction = 2) BigDecimal targetPrice,
			@Min(1) @Max(10_000_000) Integer quantity,
			@Pattern(regexp = "[A-Za-z0-9_-]{8,64}", message = "8 to 64 letters, digits, - or _") String clientKey,
			Product product,
			Variety variety,
			Validity validity,
			@Min(1) @Max(375) Integer validityMinutes,
			@Min(2) @Max(50) Integer icebergLegs) {

		public PlanRequest toRequest() {
			String broker = brokerCode == null || brokerCode.isBlank() ? BrokerSides.PAPER
					: brokerCode.trim().toUpperCase(Locale.ROOT);
			return new PlanRequest(broker, Instruments.normalize(instrument), side, entryType, entryPrice, entryTrigger,
					stopPrice, targetPrice, quantity, new EntryChoices(product, variety, validity, validityMinutes, icebergLegs));
		}
	}

	/**
	 * New prices for a plan; leave out what stays. {@code entryPrice}: a waiting LIMIT or SL entry only;
	 * {@code entryTrigger}: a waiting SL or SL_M entry only.
	 * {@code clientKey}: made when the change is opened; sending it again changes nothing.
	 */
	public record ChangeBody(
			@Positive @Digits(integer = 12, fraction = 2) BigDecimal entryPrice,
			@Positive @Digits(integer = 12, fraction = 2) BigDecimal entryTrigger,
			@Positive @Digits(integer = 12, fraction = 2) BigDecimal stopPrice,
			@Positive @Digits(integer = 12, fraction = 2) BigDecimal targetPrice,
			@NotNull @Pattern(regexp = "[A-Za-z0-9_-]{8,64}", message = "8 to 64 letters, digits, - or _") String clientKey) {

		PlanPrices prices() {
			return new PlanPrices(entryPrice, entryTrigger, stopPrice, targetPrice);
		}
	}

	/**
	 * An order. {@code status} UNKNOWN: the broker did not answer and it is being checked by
	 * {@code tag}; PENDING_SEND: being sent. {@code cancelRequested}: a cancel is on its way.
	 * {@code modifyCount}: changes sent to the broker (it allows 25); {@code changePending}: one is on its way.
	 */
	public record OrderView(long id, OrderRole role, OrderSide side, OrderType type, int quantity,
			BigDecimal limitPrice, BigDecimal triggerPrice, OrderStatus status, BigDecimal fillPrice, Instant filledAt,
			String tag, String brokerOrderId, String statusMessage, boolean cancelRequested, int modifyCount,
			boolean changePending) {

		static OrderView of(BrokerOrder o) {
			return new OrderView(o.getId(), o.getRole(), o.getSide(), o.getType(), o.getQuantity(), o.getLimitPrice(),
					o.getTriggerPrice(), o.getStatus(), o.getFillPrice(), o.getFilledAt(), o.getTag(),
					o.getBrokerOrderId(), o.getStatusMessage(), o.getCancelRequestedAt() != null, o.getModifyCount(),
					o.getChangeRequestedAt() != null);
		}
	}

	/**
	 * What a plan may choose at a broker: its products, the types, varieties and validities of its entry.
	 * {@code defaultProduct}: what a plan naming none gets, by exchange (e.g. NSE: CNC, NFO: NRML).
	 */
	public record BrokerChoices(String brokerCode, boolean simulated, List<Product> products,
			Map<String, Product> defaultProduct, List<EntryType> entryTypes, List<Variety> varieties,
			List<Validity> validities, String note) {}

	/**
	 * A GTT of a plan: its entry waiting at the broker, or the position's stop and target (PROTECT,
	 * two legs: when one fires, the other stops).
	 *
	 * @param triggerPrice ENTRY: the entry; PROTECT: the stop
	 * @param limitPrice   the limit of the order it places at that trigger
	 * @param firedLeg     which order it placed when it fired, else null
	 */
	public record GttView(long id, long planId, String brokerCode, String instrument, GttTrigger.Role role,
			OrderSide side, int quantity, Product product, BigDecimal triggerPrice, BigDecimal limitPrice,
			BigDecimal targetTrigger, BigDecimal targetLimit, BigDecimal lastPrice, GttTrigger.State state,
			String brokerGttId, String brokerStatus, String message, GttTrigger.Leg firedLeg, boolean deleteRequested,
			Instant createdAt, Instant updatedAt) {

		static GttView of(GttTrigger g) {
			return new GttView(g.getId(), g.getPlanId(), g.getBrokerCode(), g.getInstrument(), g.getRole(), g.getSide(),
					g.getQuantity(), g.getProduct(), g.getTriggerPrice(), g.getLimitPrice(), g.getTargetTrigger(),
					g.getTargetLimit(), g.getLastPrice(), g.getState(), g.getBrokerGttId(), g.getBrokerStatus(),
					g.getMessage(), g.getFiredLeg(), g.getDeleteRequestedAt() != null, g.getCreatedAt(), g.getUpdatedAt());
		}
	}

	/**
	 * One row of the order book: an order with what it belongs to. Orders are placed for plans: the
	 * actions on a row (change, cancel, exit, repeat) go through its plan.
	 *
	 * @param filledQuantity units filled: all of them once filled, fewer when the broker cancelled the rest
	 * @param triggeredAt    when the trigger of a stop order was reached (null: not yet, or it has none)
	 * @param averagePrice   the fill price, once filled
	 * @param viaGtt         a GTT placed it when it fired (it has no tag at the broker)
	 * @param tradedValue    filled units x price x multiplier; null until it has filled
	 */
	public record BookOrder(long id, long planId, String brokerCode, String instrument, OrderRole role, OrderSide side,
			OrderType type, int quantity, int filledQuantity, BigDecimal limitPrice, BigDecimal triggerPrice,
			BigDecimal averagePrice, OrderStatus status, String brokerStatus, String statusMessage, String tag,
			String brokerOrderId, Variety variety, Product product, Validity validity, Integer validityMinutes,
			boolean viaGtt, boolean cancelRequested, boolean changePending, int modifyCount, Instant createdAt,
			Instant sentAt, Instant triggeredAt, Instant filledAt, Instant updatedAt, PlanStatus planStatus,
			Side planSide, boolean planExitRequested, BigDecimal tradedValue) {

		static BookOrder of(BrokerOrder o, TradePlan p) {
			return new BookOrder(o.getId(), o.getPlanId(), o.getBrokerCode(), o.getInstrument(), o.getRole(), o.getSide(),
					o.getType(), o.getQuantity(), o.getFilledQuantity(),
					o.getLimitPrice(), o.getTriggerPrice(), o.getFillPrice(), o.getStatus(), o.getBrokerStatus(),
					o.getStatusMessage(), o.getTag(), o.getBrokerOrderId(), o.getVariety(), o.getProduct(),
					o.getValidity(), o.getValidityMinutes(), o.getGttId() != null, o.getCancelRequestedAt() != null,
					o.getChangeRequestedAt() != null, o.getModifyCount(), o.getCreatedAt(), o.getSentAt(), o.getTriggeredAt(),
					o.getFilledAt(), o.getUpdatedAt(), p.getStatus(), p.getSide(), p.isExitRequested(),
					o.getFillPrice() == null ? null : o.getFillPrice().multiply(BigDecimal.valueOf(o.getFilledQuantity()))
							.multiply(p.units()).setScale(2, java.math.RoundingMode.HALF_UP));
		}
	}

	/**
	 * A plan with the engine's checks and its orders.
	 *
	 * @param margin     the money it sets aside now (0 once it is closed, cancelled or refused)
	 * @param contractValue its full contract value, whatever it sets aside (null: its price is not known yet)
	 * @param strategyId the option strategy it is a leg of, whose stop-loss and target it follows (its own are null)
	 */
	public record PlanView(long id, String brokerCode, String instrument, Side side, EntryType entryType,
			BigDecimal entryPrice, BigDecimal entryTrigger, BigDecimal stopPrice, BigDecimal targetPrice, int quantity,
			BigDecimal riskAmount, BigDecimal margin, BigDecimal contractValue,
			PlanStatus status, BigDecimal entryFillPrice, Instant entryFilledAt, BigDecimal exitPrice,
			ExitReason exitReason, Instant closedAt, BigDecimal realizedPnl, Instant createdAt, List<Check> checks,
			List<OrderView> orders, String statusMessage, boolean exitRequested, Product product,
			Variety entryVariety, Validity entryValidity, Integer entryValidityMinutes, Integer icebergLegs,
			List<GttView> gtts, Product convertTo, BigDecimal charges, BigDecimal netPnl, Long strategyId) {

		static PlanView of(TradePlan p, List<BrokerOrder> orders) {
			return of(p, orders, List.of());
		}

		static PlanView of(TradePlan p, List<BrokerOrder> orders, List<GttTrigger> gtts) {
			return new PlanView(p.getId(), p.getBrokerCode(), p.getInstrument(), p.getSide(), p.getEntryType(),
					p.getEntryPrice(), p.getEntryTrigger(), p.getStopPrice(), p.getTargetPrice(), p.getQuantity(),
					p.getRiskAmount(), p.getStatus().isActive() ? p.getBlockedAmount() : BigDecimal.ZERO, p.contractValue(),
					p.getStatus(), p.getEntryFillPrice(), p.getEntryFilledAt(), p.getExitPrice(),
					p.getExitReason(), p.getClosedAt(), p.getRealizedPnl(), p.getCreatedAt(),
					p.getChecks().stream().map(PlanCheck::toCheck).toList(),
					orders.stream().map(OrderView::of).toList(), p.getStatusMessage(), p.isExitRequested(), p.getProduct(),
					p.getEntryVariety(), p.getEntryValidity(), p.getEntryValidityMinutes(), p.getIcebergLegs(),
					gtts.stream().map(GttView::of).toList(), p.getConvertTo(), p.getCharges(), p.getNetPnl(),
					p.getStrategyId());
		}
	}

	/** Converting an open position to another product. */
	public record ConvertBody(@jakarta.validation.constraints.NotNull Product product) {}

	/**
	 * An expired contract settled by hand (MCX, CDS, BCD, or when its price could not be read).
	 *
	 * @param price     the underlying's settlement price (an option closes at its intrinsic value from it)
	 * @param delivered settled by delivering the underlying; null: as the plan's instrument snapshot says (a
	 *                  contract whose snapshot has a rule may not be given the other one)
	 */
	public record SettleBody(
			@NotNull @jakarta.validation.constraints.PositiveOrZero @Digits(integer = 10, fraction = 4) BigDecimal price,
			Boolean delivered) {}

	/** How an open position is protected now: a GTT (lasts overnight), day orders, or nothing (in a change). */
	public enum Protection { GTT, ORDERS, NONE }

	/**
	 * An AlgoTrade position: an open plan, valued at the last price.
	 *
	 * @param lastPrice      null when no price is known
	 * @param priceTyped     the trader typed this price for paper trading: a live one does not replace it
	 * @param multiplier     what one of the quantity is worth a point: with it a screen values the position again
	 *                       as its price moves
	 * @param pnl            unrealised, at the last price (null without one)
	 * @param convertTo      a conversion on its way (null: none)
	 * @param convertTargets the products it can be converted to now
	 * @param margin         what it sets aside
	 * @param sector         what the sector limit counts it under (null: not known)
	 * @param strategyId     the option strategy it is a leg of; null: a position of its own
	 */
	public record OwnPosition(long planId, String brokerCode, String instrument, Side side, Product product,
			int quantity, BigDecimal entryPrice, BigDecimal lastPrice, boolean priceTyped, BigDecimal multiplier, BigDecimal pnl,
			BigDecimal stopPrice, BigDecimal targetPrice, Protection protection, Product convertTo, boolean exitRequested,
			List<Product> convertTargets, Instant openedAt, BigDecimal margin, String sector, Long strategyId) {}

	/** One plan of a request for many: done, or refused and why ({@code code} as for a request of its own). */
	public record BulkResult(long planId, String instrument, boolean accepted, String code, String message) {}

	/** A position as the broker holds it; {@code managed}: an AlgoTrade plan is open in it. */
	public record BrokerPositionView(String instrument, Product product, int quantity, BigDecimal averagePrice,
			BigDecimal lastPrice, BigDecimal pnl, boolean overnight, boolean managed, BigDecimal multiplier) {}

	/**
	 * Open positions: AlgoTrade's own (open plans) and, for a live broker, what the broker shows.
	 *
	 * @param brokerError why the broker's positions could not be read (null: they were, or paper)
	 * @param priceError  why the last prices could not be read (null: they were)
	 * @param warnings    what does not match between the broker and AlgoTrade (a contract multiplier)
	 */
	public record PositionsView(Instant asOf, List<OwnPosition> plans, List<BrokerPositionView> broker,
			String brokerError, String priceError, List<String> warnings) {}

	/** The demat account's shares (a live broker only); {@code error}: why they could not be read. */
	public record HoldingsView(Instant asOf, List<com.algotrade.orderservice.broker.model.BrokerHolding> holdings,
			String error) {}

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

	/** Paper slippage in percent: 0 (off) to 1. */
	public record SlippageBody(@NotNull @DecimalMin("0") @DecimalMax("1") @Digits(integer = 1, fraction = 4) BigDecimal percent) {}

	public record SlippageView(BigDecimal percent) {}

	public record ResetBody(@NotNull @DecimalMin("10000") @DecimalMax("1000000000") BigDecimal startingCapital) {}

	/** Which plans: OPEN (waiting or open), TODAY (created or closed today, and all active), RECENT (last 50). */
	public enum PlanList {
		OPEN, TODAY, RECENT
	}
}
