package com.algotrade.notification.clients;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * One trader's audit of a period, as order-service works it out ({@code GET /internal/v1/audits}; the
 * meaning of each figure is said there, in TradeAudit and Totals). Nothing is calculated again here.
 */
public record Audit(long userId, TradingMode mode, LocalDate from, LocalDate to, Totals totals, int refusedEntries,
		Comparison compared, List<InstrumentResult> instruments, List<LosingTrade> losingTrades) {

	public record Totals(int trades, int wins, int losses, BigDecimal successPercent, int fills, BigDecimal won,
			BigDecimal lost, BigDecimal grossPnl, Costs costs, BigDecimal netPnl, BigDecimal invested,
			BigDecimal returnBeforePercent, BigDecimal returnAfterPercent, Shares ofWinnings) {}

	public record Costs(BigDecimal brokerage, BigDecimal exchangeFee, BigDecimal sebiFee, BigDecimal ipft,
			BigDecimal dpCharge, BigDecimal pledge, BigDecimal interest, BigDecimal fees, BigDecimal stt, BigDecimal stampDuty, BigDecimal gst, BigDecimal taxes,
			BigDecimal total, int notRecorded) {}

	public record Shares(BigDecimal lossesPercent, BigDecimal feesPercent, BigDecimal taxesPercent, BigDecimal keptPercent) {}

	public record Comparison(LocalDate from, LocalDate to, Totals totals, BigDecimal netChange, BigDecimal netChangePercent) {}

	public record InstrumentResult(String instrument, int trades, int wins, int losses, BigDecimal grossPnl,
			BigDecimal charges, BigDecimal netPnl) {}

	public record LosingTrade(String instrument, String side, String product, int quantity, BigDecimal entryPrice,
			BigDecimal exitPrice, String exitReason, BigDecimal realizedPnl) {}
}
