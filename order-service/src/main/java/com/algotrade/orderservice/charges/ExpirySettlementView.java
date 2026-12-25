package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import com.algotrade.orderservice.charges.ExpirySettlement.Outcome;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.trading.SettlementType;

/**
 * How an expired plan was settled and what that cost; {@code total} null: not recorded. The contract is as
 * the plan's snapshot kept it ({@code snapshotBroker}'s list at {@code snapshotAt}).
 */
public record ExpirySettlementView(String instrument, Side side, String underlying, String instrumentType,
		LocalDate expiry, BigDecimal strike, SettlementType settlementType, String snapshotBroker, Instant snapshotAt,
		String spot, BigDecimal settlePrice, String priceSource, boolean verified, BigDecimal entryPrice,
		BigDecimal value, int quantity, BigDecimal multiplier, BigDecimal realizedPnl, Outcome outcome, boolean manual,
		BigDecimal turnover, BigDecimal brokerage, BigDecimal stt, BigDecimal exchangeFee, BigDecimal sebiFee,
		BigDecimal stampDuty, BigDecimal ipft, BigDecimal gst, BigDecimal total, String ratesBroker, String rateIds,
		String note, Instant settledAt) {

	public static ExpirySettlementView of(ExpirySettlement s) {
		return new ExpirySettlementView(s.getInstrument(), s.getSide(), s.getUnderlying(), s.getInstrumentType(),
				s.getExpiry(), s.getStrike(), s.getSettlementType(), s.getSnapshotBroker(), s.getSnapshotAt(), s.getSpot(),
				s.getSettlePrice(), s.getPriceSource(), s.isVerified(), s.getEntryPrice(), s.getValue(), s.getQuantity(),
				s.getMultiplier(), s.getRealizedPnl(), s.getOutcome(), s.isManual(), s.getTurnover(), s.getBrokerage(),
				s.getStt(), s.getExchangeFee(), s.getSebiFee(), s.getStampDuty(), s.getIpft(), s.getGst(), s.getTotal(),
				s.getRatesBroker(), s.getRateIds(), s.getNote(), s.getSettledAt());
	}
}
