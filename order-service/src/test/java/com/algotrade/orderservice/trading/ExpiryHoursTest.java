package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Map;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.algotrade.orderservice.config.ExpiryProperties;
import com.algotrade.orderservice.config.TradingProperties;

/** Contracts on an index stop at 15:30 on their expiry day; those settled in shares trade through the closing auction. */
class ExpiryHoursTest {

	static final LocalDate EXPIRY = LocalDate.parse("2026-12-29");

	@ParameterizedTest
	@CsvSource({ "NFO, CASH, 15:30", "NFO, PHYSICAL, 15:45", "BFO, PHYSICAL, 15:45", "MCX, CASH, 23:55", "CDS, CASH, 12:30",
			"MCX, PHYSICAL, 23:55" })
	void eachContractHasItsOwnClose(String exchange, SettlementType settles, LocalTime close) {
		assertThat(ExpiryProperties.defaults().closeOf(exchange, settles == SettlementType.PHYSICAL)).isEqualTo(close);
	}

	@ParameterizedTest
	@CsvSource({ "CASH, 2026-12-29T15:30:00+05:30", "PHYSICAL, 2026-12-29T15:40:00+05:30" })
	void theSettingsDecide(SettlementType settles, String stops) {
		ExpiryHours hours = new ExpiryHours(new ExpiryProperties(null, Map.of("NFO", LocalTime.of(15, 40))),
				new TradingProperties(ZoneId.of("Asia/Kolkata")));
		InstrumentSnapshot contract = new InstrumentSnapshot("ZERODHA", Instant.EPOCH, "INFY", "CE", EXPIRY,
				new BigDecimal("1500"), 400, settles, "NSE:INFY");

		assertThat(hours.stopsTrading("NFO:INFY26DEC1500CE", contract)).isEqualTo(OffsetDateTime.parse(stops).toInstant());
	}
}
