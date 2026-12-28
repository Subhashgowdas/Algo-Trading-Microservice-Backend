package com.algotrade.orderservice.fyers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.instruments.InstrumentCatalog;

/** AlgoTrade's names and Fyers's, both ways. */
class FyersSymbolsTest {

	static final JsonMapper JSON = JsonMapper.builder().build();

	InstrumentCatalog catalog = FyersApi.catalog();
	FyersSymbols symbols = new FyersSymbols(catalog, Clock.systemUTC());

	@ParameterizedTest
	@CsvSource({ "NSE:INFY,NSE:INFY-EQ,10", "NSE:BAJAJ-AUTO,NSE:BAJAJ-AUTO-EQ,10", "BSE:INFY,BSE:INFY-A,10",
			"NFO:NIFTY26DECFUT,NSE:NIFTY26DECFUT,11", "NFO:M&M26DEC3000CE,NSE:M&M26DEC3000CE,11",
			"BFO:SENSEX26D3180000PE,BSE:SENSEX26D3180000PE,11", "MCX:CRUDEOIL26JANFUT,MCX:CRUDEOIL26JANFUT,20",
			"CDS:USDINR26DECFUT,NSE:USDINR26DECFUT,12" })
	void anInstrumentHasOneNameHereAndOneAtFyers(String ours, String theirs, int segment) {
		assertThat(symbols.toFyers(ours)).isEqualTo(theirs);
		assertThat(FyersSymbols.fromFyers(JSON.createObjectNode().put("symbol", theirs).put("segment", segment)))
				.contains(ours);
	}

	@Test
	void theListIsAskedOnceForAShareAndNeverForAContract() {
		symbols.toFyers("NSE:INFY");
		symbols.toFyers("NSE:INFY");
		symbols.toFyers("NFO:NIFTY26DECFUT");

		verify(catalog, times(1)).find(any(), any(), any());
	}

	@Test
	void withoutTheListAnNseShareCanStillBeSoldButABseOneIsNotGuessed() {
		InstrumentCatalog down = mock(InstrumentCatalog.class);
		when(down.find(any(), any(), any())).thenThrow(new BrokerDataException(Reason.UNAVAILABLE, "down"));
		FyersSymbols blind = new FyersSymbols(down, Clock.systemUTC());

		assertThat(blind.toFyers("NSE:INFY")).isEqualTo("NSE:INFY-EQ");
		assertThat(blind.toFyers("NSE:BAJAJ-AUTO")).isEqualTo("NSE:BAJAJ-AUTO-EQ");
		assertThat(blind.toFyers("NSE:XYZ-BE")).isEqualTo("NSE:XYZ-BE");
		assertThatThrownBy(() -> blind.toFyers("BSE:INFY")).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("BSE:INFY");
	}

	@Test
	void whatAlgoTradeDoesNotTradeHasNoName() {
		assertThat(FyersSymbols.fromFyers(JSON.createObjectNode().put("symbol", "INF846K01EW2").put("segment", 10))).isEmpty();
		assertThat(FyersSymbols.fromFyers(JSON.createObjectNode().put("symbol", "NSE:GOLD26DECFUT").put("segment", 20))).isEmpty();
		assertThatThrownBy(() -> symbols.toFyers("BCD:USDINR26DECFUT")).isInstanceOf(IllegalArgumentException.class);
	}
}
