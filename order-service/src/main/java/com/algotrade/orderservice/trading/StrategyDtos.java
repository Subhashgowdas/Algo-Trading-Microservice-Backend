package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.discipline.StrategyDecision;
import com.algotrade.orderservice.trading.TradingDtos.PlanView;

/** Bodies of the option strategies API. Money in rupees. */
public final class StrategyDtos {

	/** Legs one strategy may have. */
	public static final int MOST_LEGS = 10;

	private StrategyDtos() {}

	/** One option of it. {@code side}: LONG buys it, SHORT sells it. {@code quantity}: units, in whole lots. */
	public record LegBody(@NotBlank @Size(max = 50) String instrument, @NotNull Side side,
			@NotNull @Min(1) @Max(10_000_000) Integer quantity) {}

	/**
	 * A strategy to check or place.
	 *
	 * @param brokerCode none: the side's own
	 * @param product    none: carried forward (NRML)
	 * @param stopLoss   the combined loss that closes every leg; none: only when the most it can lose is limited
	 * @param target     the combined profit that closes every leg; none: no target
	 * @param clientKey  needed to place it: made when the strategy is opened on the screen; the same key again places
	 *                   nothing twice
	 */
	public record StrategyBody(@Size(max = 30) String brokerCode, @NotBlank @Size(max = 60) String name,
			@NotEmpty @Size(max = MOST_LEGS) List<@NotNull @Valid LegBody> legs, Product product,
			@Positive @Digits(integer = 12, fraction = 2) BigDecimal stopLoss,
			@Positive @Digits(integer = 12, fraction = 2) BigDecimal target,
			@Pattern(regexp = "[A-Za-z0-9_-]{8,64}", message = "8 to 64 letters, digits, - or _") String clientKey) {}

	/** New stop-loss and target; one left out is taken off. */
	public record ExitsBody(@Positive @Digits(integer = 12, fraction = 2) BigDecimal stopLoss,
			@Positive @Digits(integer = 12, fraction = 2) BigDecimal target) {}

	/** What a leg would be entered at. {@code lastPrice} and {@code limitPrice} null: it has no price now. */
	public record LegPrice(String instrument, BigDecimal lastPrice, BigDecimal limitPrice) {}

	/** What the engine decides now, and the prices it did so on. */
	public record StrategyCheck(StrategyDecision decision, List<LegPrice> legs) {}

	/** {@code strategy} null: refused, and nothing was placed; {@code decision} null: it was placed before. */
	public record StrategyPlaced(StrategyView strategy, StrategyDecision decision) {}

	/**
	 * A strategy with its legs.
	 *
	 * @param maxLoss     the most it can lose at expiry; null: not limited
	 * @param margin      what its open legs set aside now
	 * @param realizedPnl what its closed legs made
	 * @param charges     of every fill so far
	 */
	public record StrategyView(long id, String brokerCode, String name, String underlying, Product product,
			StrategyStatus status, String statusMessage, ExitReason exitReason, BigDecimal stopLoss, BigDecimal target,
			BigDecimal maxLoss, BigDecimal riskAmount, BigDecimal margin, BigDecimal realizedPnl, BigDecimal charges,
			Instant createdAt, Instant openedAt, Instant closedAt, List<PlanView> legs) {

		static StrategyView of(OptionStrategy s, List<PlanView> legs) {
			return new StrategyView(s.getId(), s.getBrokerCode(), s.getName(), s.getUnderlying(), s.getProduct(),
					s.getStatus(), s.getStatusMessage(), s.getExitReason(), s.getStopLoss(), s.getTarget(), s.getMaxLoss(),
					s.getRiskAmount(), sum(legs.stream().map(PlanView::margin).toList()),
					sum(legs.stream().map(PlanView::realizedPnl).toList()), sum(legs.stream().map(PlanView::charges).toList()),
					s.getCreatedAt(), s.getOpenedAt(), s.getClosedAt(), legs);
		}

		private static BigDecimal sum(List<BigDecimal> amounts) {
			return amounts.stream().filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
		}
	}

	/** Which strategies: OPEN (being placed, open or being closed), RECENT (the last 50). */
	public enum StrategyList {
		OPEN, RECENT
	}
}
