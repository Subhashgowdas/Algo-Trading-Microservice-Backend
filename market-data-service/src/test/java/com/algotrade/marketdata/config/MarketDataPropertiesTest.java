package com.algotrade.marketdata.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.config.MarketDataProperties.Fyers;

/** application.yaml says what the code reads. */
class MarketDataPropertiesTest {

	final MarketDataProperties settings = TestSettings.with(Map.of());

	@Test
	void bothBrokersAreOffUntilTurnedOnAndZerodhaComesFirst() {
		assertThat(settings.kite().enabled()).isFalse();
		assertThat(settings.fyers().enabled()).isFalse();
		assertThat(settings.feedOrder()).containsExactly("ZERODHA", "FYERS");
		assertThat(TestSettings.with(Map.of("FYERS_DATA_ENABLED", "true")).fyers().enabled()).isTrue();
	}

	@Test
	void fyersIsAskedLessThanEachPlanAllows() {
		Fyers fyers = settings.fyers();
		assertThat(fyers.plan()).isEqualTo(Fyers.PlanChoice.AUTO);
		assertThat(fyers.standard().perSecond()).isLessThan(5);
		assertThat(fyers.standard().perMinute()).isLessThan(50);
		assertThat(fyers.standard().perDay()).isLessThan(5_000);
		assertThat(fyers.standard().streamed()).isEqualTo(100);
		assertThat(fyers.prime().perMinute()).isLessThan(500);
		assertThat(fyers.prime().streamed()).isEqualTo(5_000);
		assertThat(fyers.indexAliases()).containsEntry("BSE:METAL-INDEX", "METAL INDEX");
		assertThat(fyers.lists()).hasSize(6);
	}

	@Test
	void aBrokersOwnPaceReplacesTheCommonOne() {
		MarketDataProperties fyers = settings.at(settings.fyers().pace());
		assertThat(settings.history().todayFor()).isEqualTo(Duration.ofSeconds(30));
		assertThat(fyers.history().todayFor()).isEqualTo(Duration.ofSeconds(60));
		assertThat(fyers.options().scanFor()).isEqualTo(Duration.ofMinutes(5));
		assertThat(fyers.history().sessionClose()).isEqualTo(settings.history().sessionClose());
	}

	@Test
	void theTradingHoursAreSettings() {
		assertThat(settings.history().sessionClose()).containsEntry("NSE", LocalTime.of(15, 40)).containsEntry("NFO", LocalTime.of(15, 45))
				.containsEntry("MCX", LocalTime.of(23, 55));
		assertThat(settings.history().specialSessions()).isEmpty();
		MarketDataProperties muhurat = TestSettings.with(Map.of("app.history.special-sessions[0].day", "2027-10-29",
				"app.history.special-sessions[0].open", "18:15", "app.history.special-sessions[0].close", "19:15"));
		assertThat(muhurat.history().specialSessions()).singleElement()
				.satisfies(s -> assertThat(s.day()).isEqualTo(LocalDate.of(2027, 10, 29)));
	}

	@Test
	void anIndexContractExpiresAtItsOwnTimeAndAStocksAfterTheClosingAuction() {
		LocalDate day = LocalDate.of(2026, 12, 29);
		var options = settings.options();
		assertThat(options.expiresAt("NFO", "NIFTY", day, settings.zone())).isEqualTo(day.atTime(15, 30).atZone(settings.zone()).toInstant());
		assertThat(options.expiresAt("NFO", "SBIN", day, settings.zone())).isEqualTo(day.atTime(15, 45).atZone(settings.zone()).toInstant());
		assertThat(options.expiresAt("MCX", "CRUDEOIL", day, settings.zone())).isEqualTo(day.atTime(23, 55).atZone(settings.zone()).toInstant());
	}
}
