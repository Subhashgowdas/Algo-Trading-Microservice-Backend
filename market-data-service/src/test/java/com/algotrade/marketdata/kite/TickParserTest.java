package com.algotrade.marketdata.kite;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;

/** Kite's binary tick packets, mode by mode, as kite.trade/docs/connect/v3/websocket describes them. */
class TickParserTest {

	static final Instant NOW = Instant.parse("2026-12-23T05:00:00Z");
	/** NSE INFY: segment byte 1. */
	static final long INFY = 408065;
	/** NIFTY 50: segment byte 9 (indices). */
	static final long NIFTY = 256265;
	/** A CDS contract: segment byte 3. */
	static final long USDINR = (1234L << 8) | 3;

	@Test
	void anLtpPacketIsTheLastPriceInRupees() {
		List<Tick> ticks = TickParser.parse(Packets.message(List.of(Packets.ltp(INFY, 152345))), NOW);
		assertThat(ticks).singleElement().satisfies(t -> {
			assertThat(t.token()).isEqualTo(INFY);
			assertThat(t.lastPrice()).isEqualByComparingTo("1523.45");
			assertThat(t.mode()).isEqualTo(Mode.LTP);
			assertThat(t.volume()).isNull();
			assertThat(t.source()).isEqualTo(Tick.STREAM);
			assertThat(t.receivedAt()).isEqualTo(NOW);
		});
	}

	@Test
	void aQuotePacketCarriesVolumeAndTheDaysPrices() {
		Tick t = TickParser.parse(Packets.message(List.of(Packets.quote(INFY, 152345, 10, 151000, 987654, 1111, 2222,
				150000, 153000, 149500, 150500))), NOW).getFirst();
		assertThat(t.mode()).isEqualTo(Mode.QUOTE);
		assertThat(t.lastQuantity()).isEqualTo(10);
		assertThat(t.averagePrice()).isEqualByComparingTo("1510.00");
		assertThat(t.volume()).isEqualTo(987654);
		assertThat(t.buyQuantity()).isEqualTo(1111);
		assertThat(t.sellQuantity()).isEqualTo(2222);
		assertThat(t.open()).isEqualByComparingTo("1500");
		assertThat(t.high()).isEqualByComparingTo("1530");
		assertThat(t.low()).isEqualByComparingTo("1495");
		assertThat(t.close()).isEqualByComparingTo("1505");
		assertThat(t.oi()).isNull();
		assertThat(t.bids()).isNull();
	}

	@Test
	void aFullPacketAddsTimesOpenInterestAndFiveLevelsOfDepth() {
		long lastTrade = 1_766_465_000L;
		long exchange = 1_766_465_005L;
		Tick t = TickParser.parse(Packets.message(List.of(Packets.full(INFY, 20000, 5000, 19000, lastTrade, 75000,
				exchange))), NOW).getFirst();
		assertThat(t.mode()).isEqualTo(Mode.FULL);
		assertThat(t.lastPrice()).isEqualByComparingTo("200");
		assertThat(t.lastTradeTime()).isEqualTo(Instant.ofEpochSecond(lastTrade));
		assertThat(t.exchangeTime()).isEqualTo(Instant.ofEpochSecond(exchange));
		assertThat(t.at()).isEqualTo(Instant.ofEpochSecond(exchange));
		assertThat(t.oi()).isEqualTo(75000);
		assertThat(t.oiDayHigh()).isEqualTo(75010);
		assertThat(t.oiDayLow()).isEqualTo(74990);
		assertThat(t.bids()).hasSize(5);
		assertThat(t.asks()).hasSize(5);
		assertThat(t.bestBid().price()).isEqualByComparingTo("199.95");
		assertThat(t.bestBid().quantity()).isEqualTo(100);
		assertThat(t.bestBid().orders()).isEqualTo(3);
		assertThat(t.bestAsk().price()).isEqualByComparingTo("200.05");
		assertThat(t.bestAsk().quantity()).isEqualTo(200);
		assertThat(t.asks().getLast().price()).isEqualByComparingTo("200.09");
	}

	@Test
	void anIndexHasNoVolumeAndItsFullPacketHasTheExchangeTime() {
		Tick quote = TickParser.parse(Packets.message(List.of(Packets.index(NIFTY, 2410050, 2420000, 2400000, 2405000,
				2401000, null))), NOW).getFirst();
		assertThat(quote.mode()).isEqualTo(Mode.QUOTE);
		assertThat(quote.lastPrice()).isEqualByComparingTo("24100.50");
		assertThat(quote.high()).isEqualByComparingTo("24200");
		assertThat(quote.low()).isEqualByComparingTo("24000");
		assertThat(quote.open()).isEqualByComparingTo("24050");
		assertThat(quote.close()).isEqualByComparingTo("24010");
		assertThat(quote.volume()).isNull();
		assertThat(quote.exchangeTime()).isNull();

		Tick full = TickParser.parse(Packets.message(List.of(Packets.index(NIFTY, 2410050, 2420000, 2400000, 2405000,
				2401000, 1_766_465_000L))), NOW).getFirst();
		assertThat(full.mode()).isEqualTo(Mode.FULL);
		assertThat(full.exchangeTime()).isEqualTo(Instant.ofEpochSecond(1_766_465_000L));
	}

	@Test
	void currencyPricesAreInTenMillionthsOfARupee() {
		Tick t = TickParser.parse(Packets.message(List.of(Packets.ltp(USDINR, 853_125_000))), NOW).getFirst();
		assertThat(t.lastPrice()).isEqualByComparingTo(new BigDecimal("85.3125"));
	}

	@Test
	void manyPacketsInOneMessageAreAllRead() {
		List<Tick> ticks = TickParser.parse(Packets.message(List.of(Packets.ltp(INFY, 100), Packets.ltp(NIFTY, 200),
				Packets.quote(INFY, 300, 1, 300, 1, 1, 1, 300, 300, 300, 300))), NOW);
		assertThat(ticks).extracting(Tick::token).containsExactly(INFY, NIFTY, INFY);
	}

	@Test
	void aHeartbeatACutOffMessageAndAnUnknownPacketGiveNothingMadeUp() {
		assertThat(TickParser.parse(ByteBuffer.wrap(new byte[] { 0 }), NOW)).isEmpty();
		ByteBuffer full = Packets.message(List.of(Packets.ltp(INFY, 100), Packets.ltp(NIFTY, 200)));
		ByteBuffer cut = ByteBuffer.wrap(java.util.Arrays.copyOf(full.array(), full.limit() - 3));
		assertThat(TickParser.parse(cut, NOW)).extracting(Tick::token).containsExactly(INFY);
		assertThat(TickParser.parse(Packets.message(List.of(new byte[12])), NOW)).isEmpty();
	}

	@Test
	void aLighterTickKeepsWhatAFullerOneGave() {
		Tick full = TickParser.parse(Packets.message(List.of(Packets.full(INFY, 20000, 5000, 19000, 1, 7, 2))), NOW)
				.getFirst();
		Tick ltp = TickParser.parse(Packets.message(List.of(Packets.ltp(INFY, 20100))), NOW.plusSeconds(1)).getFirst();
		Tick merged = ltp.over(full);
		assertThat(merged.lastPrice()).isEqualByComparingTo("201");
		assertThat(merged.volume()).isEqualTo(5000);
		assertThat(merged.oi()).isEqualTo(7);
		assertThat(merged.bids()).hasSize(5);
		assertThat(merged.mode()).isEqualTo(Mode.FULL);
		assertThat(merged.receivedAt()).isEqualTo(NOW.plusSeconds(1));
	}
}
