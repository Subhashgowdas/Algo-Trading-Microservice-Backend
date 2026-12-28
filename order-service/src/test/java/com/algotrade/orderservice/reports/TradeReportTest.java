package com.algotrade.orderservice.reports;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.charges.Segment;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.reports.TradeReport.ClosedTrade;
import com.algotrade.orderservice.reports.TradeReport.TaxLine;
import com.algotrade.orderservice.trading.ExitReason;

/** Under which income tax head a trade counts, and what each head comes to. */
class TradeReportTest {

	private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	private static final Instant BOUGHT = Instant.parse("2025-06-10T05:00:00Z");

	@Test
	void sharesSoldTheSameDayAreIntradayWhateverTheProduct() {
		assertThat(head(Segment.EQ_DELIVERY, "2025-06-10T09:00:00Z")).isEqualTo(TaxClass.INTRADAY);
		assertThat(head(Segment.EQ_INTRADAY, "2025-06-10T09:00:00Z")).isEqualTo(TaxClass.INTRADAY);
	}

	@Test
	void sharesAreLongTermAfterTwelveMonths() {
		assertThat(head(Segment.EQ_DELIVERY, "2025-06-11T05:00:00Z")).isEqualTo(TaxClass.SHORT_TERM);
		assertThat(head(Segment.EQ_DELIVERY, "2026-06-10T05:00:00Z")).isEqualTo(TaxClass.SHORT_TERM);
		assertThat(head(Segment.EQ_MTF, "2026-06-11T05:00:00Z")).isEqualTo(TaxClass.LONG_TERM);
	}

	@Test
	void futuresAndOptionsAreBusinessIncomeHoweverLongTheyAreHeld() {
		assertThat(head(Segment.OPT, "2025-06-10T09:00:00Z")).isEqualTo(TaxClass.DERIVATIVES);
		assertThat(head(Segment.COM_FUT, "2026-07-10T09:00:00Z")).isEqualTo(TaxClass.DERIVATIVES);
	}

	@Test
	void turnoverCountsProfitsAndLossesAlike() {
		LocalDate day = LocalDate.of(2026, 12, 24);
		TradeReport report = TradeReport.of(new DayRange(day, day), "PAPER",
				List.of(trade("500", "40"), trade("-300", "35.50"), trade("100", null)));

		TaxLine line = report.tax().getFirst();
		assertThat(report.tax()).hasSize(1);
		assertThat(line.taxClass()).isEqualTo(TaxClass.DERIVATIVES);
		assertThat(line.trades()).isEqualTo(3);
		assertThat(line.profits()).isEqualByComparingTo("600");
		assertThat(line.losses()).isEqualByComparingTo("300");
		assertThat(line.grossPnl()).isEqualByComparingTo("300");
		assertThat(line.turnover()).isEqualByComparingTo("900");
		assertThat(line.charges()).isEqualByComparingTo("75.50");
		assertThat(line.notRecorded()).isEqualTo(1);
	}

	private static TaxClass head(Segment segment, String closed) {
		return TaxClass.of(segment, BOUGHT, Instant.parse(closed), IST);
	}

	private static ClosedTrade trade(String pnl, String charges) {
		return new ClosedTrade(1, "NFO:NIFTY26DECFUT", Side.LONG, Product.NRML, 65, BigDecimal.TEN, BOUGHT, BigDecimal.ONE,
				BOUGHT, ExitReason.TARGET, new BigDecimal(pnl), charges == null ? null : new BigDecimal(charges), null,
				TaxClass.DERIVATIVES);
	}
}
