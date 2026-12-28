package com.algotrade.marketdata.options;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.options.Underlyings.Kind;
import com.algotrade.marketdata.options.Underlyings.Underlying;
import com.algotrade.marketdata.port.InstrumentCatalog;

class UnderlyingsTest {

	final InstrumentCatalog index = mock(InstrumentCatalog.class);
	final Underlyings underlyings = new Underlyings(index,
			new MarketDataProperties.Options(0.065, 15, 50, Map.of("NIFTY", "NSE:NIFTY 50"), Map.of(), Map.of(), null, null));

	@BeforeEach
	void setUp() {
		when(index.underlyings(anyLong(), anyString())).thenReturn(List.of());
		when(index.underlyings(anyLong(), eq("NFO"))).thenReturn(List.of("ABB", "INFY", "NIFTY"));
		when(index.underlyings(anyLong(), eq("MCX"))).thenReturn(List.of("CRUDEOIL"));
		when(index.listed("MCX:CRUDEOIL")).thenReturn(java.util.Optional.of(com.algotrade.marketdata.instruments.Csv.snapshot().byName().get("MCX:CRUDEOIL")));
		when(index.underlyings(anyLong(), eq("CDS"))).thenReturn(List.of("USDINR"));
	}

	@Test
	void everyExchangeIsListedWithIndicesFirstAndTheInstrumentEachIsPricedOn() {
		assertThat(underlyings.list(7, null)).containsExactlyInAnyOrder(
				new Underlying("NFO", "NIFTY", Kind.INDEX, "NSE:NIFTY 50"),
				new Underlying("NFO", "ABB", Kind.STOCK, "NSE:ABB"),
				new Underlying("NFO", "INFY", Kind.STOCK, "NSE:INFY"),
				new Underlying("MCX", "CRUDEOIL", Kind.COMMODITY, "MCX:CRUDEOIL"),
				new Underlying("CDS", "USDINR", Kind.CURRENCY, null));
		assertThat(underlyings.list(7, "nfo")).extracting(Underlying::name).containsExactly("NIFTY", "ABB", "INFY");
	}
}
