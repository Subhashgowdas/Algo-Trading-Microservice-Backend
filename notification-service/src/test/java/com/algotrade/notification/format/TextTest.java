package com.algotrade.notification.format;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TextTest {

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = { "0 | ₹0.00", "999.5 | ₹999.50", "1000 | ₹1,000.00", "123456.789 | ₹1,23,456.79",
			"-12345678.9 | -₹1,23,45,678.90" })
	void moneyIsGroupedTheIndianWay(BigDecimal amount, String text) {
		assertThat(Text.money(amount)).isEqualTo(text);
	}

	@Test
	void gainsCarryASignAndUnknownFiguresADash() {
		assertThat(Text.change(new BigDecimal("5"))).isEqualTo("+₹5.00");
		assertThat(Text.change(new BigDecimal("-5"))).isEqualTo("-₹5.00");
		assertThat(Text.change(null)).isEqualTo("–");
		assertThat(Text.percent(new BigDecimal("60.00"))).isEqualTo("60 %");
		assertThat(Text.percent(new BigDecimal("0.00"))).isEqualTo("0 %");
		assertThat(Text.percentChange(new BigDecimal("1.50"))).isEqualTo("+1.5 %");
		assertThat(Text.percent(null)).isEqualTo("–");
	}

	@Test
	void periodsAndCodesReadAsWords() {
		LocalDate thursday = LocalDate.of(2026, 12, 24);
		assertThat(Text.days(thursday, thursday)).isEqualTo("Thu 24 Dec 2026");
		assertThat(Text.days(thursday.minusDays(6), thursday)).isEqualTo("Fri 18 Dec – Thu 24 Dec 2026");
		assertThat(Text.days(thursday, thursday.plusDays(10))).isEqualTo("Thu 24 Dec 2026 – Sun 3 Jan 2027");
		assertThat(Text.words("GTT_STOP_UNFILLED")).isEqualTo("GTT stop unfilled");
		assertThat(Text.words("STOP_LOSS")).isEqualTo("Stop loss");
		assertThat(Text.words(null)).isEqualTo("–");
	}
}
