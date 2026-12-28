package com.algotrade.marketdata.fyers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.config.TestSettings;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.DeepDepth;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.ticker.FakeSocket;
import com.algotrade.marketdata.ticker.OrderBooks;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.Tick.Depth;
import com.algotrade.security.brokersession.BrokerSession;

/** Order books beyond five levels: Fyers's tick-by-tick socket, and what a screen gets while it is up and when it is not. */
class FyersDepthTickerTest {

	static final long SBIN = 10100000003045L;
	static final long INFY = 10100000001594L;

	final TestClock clock = new TestClock("2026-12-23T10:00:00");
	final InstrumentCatalog catalog = mock(InstrumentCatalog.class);
	final List<FakeSocket> sockets = new ArrayList<>();
	final List<Map<String, String>> headers = new ArrayList<>();
	final MarketDataProperties.Fyers settings = TestSettings.with(Map.of()).fyers();
	final Instrument sbin = share(SBIN, "SBIN");
	final Instrument infy = share(INFY, "INFY");
	final OrderBooks books = OrderBooks.of(
			new DeepDepth(FyersDepthTicker::gives, 20, c -> new FyersDepthTicker(settings, c, s -> settings.standard())),
			new BrokerAccess(FyersFeed.BROKER, true, u -> Optional.of(new BrokerSession("APP-100", "tok"))), catalog, clock,
			(uri, sent, listener) -> {
				headers.add(sent);
				FakeSocket s = new FakeSocket(listener);
				sockets.add(s);
				listener.onOpen(s);
				return CompletableFuture.completedFuture(s);
			});

	@BeforeEach
	void setUp() {
		when(catalog.byToken(anyLong())).thenReturn(Optional.empty());
		when(catalog.byToken(SBIN)).thenReturn(Optional.of(sbin));
		when(catalog.byToken(INFY)).thenReturn(Optional.of(infy));
	}

	private static Instrument share(long token, String symbol) {
		return new Instrument(token, "NSE", symbol, symbol, Instrument.SHARE, "NSE", null, null, new BigDecimal("0.05"), 1,
				"NSE:" + symbol + "-EQ");
	}

	/** SBIN at 1000 with the five levels of the price socket. */
	private Tick price() {
		List<Depth> five = List.of(new Depth(new BigDecimal("999.95"), 1, 1), new Depth(new BigDecimal("999.90"), 1, 1));
		return new Tick(SBIN, new BigDecimal("1000"), null, null, null, null, null, null, null, null, null, null, null, null, null,
				null, five, five, Mode.FULL, Tick.STREAM, clock.instant());
	}

	@Test
	void anOpenBookIsSubscribedAndReplacesTheFiveLevels() {
		books.open(7, List.of(sbin));
		books.tick();

		assertThat(headers).singleElement().isEqualTo(Map.of("Authorization", "APP-100:tok"));
		assertThat(sockets.getFirst().sent).hasSize(2);
		assertThat(sockets.getFirst().sent.getFirst()).contains("\"subs\":1", "\"NSE:SBIN-EQ\"", "\"mode\":\"depth\"", "\"channel\":\"1\"");
		assertThat(sockets.getFirst().sent.getLast()).contains("\"type\":2", "\"resumeChannels\":[\"1\"]");
		assertThat(books.deepen(price()).bids()).as("nothing heard yet").hasSize(2);

		byte[][] levels = new byte[60][];
		for (int i = 0; i < 30; i++) {
			levels[i] = level(4, i, 99995L - 5 * i, 100L + i, 3L);
			levels[30 + i] = level(3, i, 100000L + 5 * i, 200L + i, 4L);
		}
		sockets.getFirst().deliver(message(true, SBIN, levels));

		Tick deep = books.deepen(price());
		assertThat(deep.lastPrice()).isEqualByComparingTo("1000");
		assertThat(deep.bids()).hasSize(20);
		assertThat(deep.bids().getFirst()).isEqualTo(new Depth(new BigDecimal("999.95"), 100, 3));
		assertThat(deep.bids().getLast().price()).isEqualByComparingTo("999.00");
		assertThat(deep.asks().getFirst()).isEqualTo(new Depth(new BigDecimal("1000.00"), 200, 4));
	}

	@Test
	void aChangeTouchesOnlyWhatItNamesAndASnapshotStartsAgain() {
		books.open(7, List.of(sbin));
		books.tick();
		FakeSocket s = sockets.getFirst();
		s.deliver(message(true, SBIN, level(4, 0, 99995L, 100L, 3L), level(4, 1, 99990L, 50L, 1L), level(4, 2, 99985L, 40L, 1L),
				level(3, 0, 100000L, 10L, 1L), level(3, 1, 100005L, 10L, 1L)));
		long before = books.seq(SBIN);

		s.deliver(message(false, SBIN, level(4, 0, null, 75L, null), level(4, 1, null, 0L, null)));

		assertThat(books.seq(SBIN)).isGreaterThan(before);
		assertThat(books.deepen(price()).bids()).containsExactly(new Depth(new BigDecimal("999.95"), 75, 3),
				new Depth(new BigDecimal("999.85"), 40, 1));

		s.deliver(message(true, SBIN, level(4, 0, 100100L, 5L, 1L), level(4, 1, 100095L, 5L, 1L), level(3, 0, 100105L, 5L, 1L),
				level(3, 1, 100110L, 5L, 1L)));
		assertThat(books.deepen(price()).bids()).extracting(Depth::quantity).containsExactly(5L, 5L);
	}

	@Test
	void theFiveLevelsStayWhenTheSocketIsDownOrTheBookIsNotOfThisPrice() {
		books.open(7, List.of(sbin));
		books.tick();
		FakeSocket s = sockets.getFirst();
		byte[] elsewhere = join(level(4, 0, 9_999_500L, 1L, 1L), level(4, 1, 9_999_000L, 1L, 1L), level(3, 0, 10_000_000L, 1L, 1L),
				level(3, 1, 10_000_500L, 1L, 1L));
		s.deliver(message(true, SBIN, elsewhere));
		assertThat(books.deepen(price())).isEqualTo(price());

		s.deliver(message(true, SBIN, level(4, 0, 99995L, 9L, 1L), level(4, 1, 99990L, 9L, 1L), level(3, 0, 100000L, 9L, 1L),
				level(3, 1, 100005L, 9L, 1L)));
		assertThat(books.deepen(price()).bestBid().quantity()).isEqualTo(9);
		s.drop();
		assertThat(books.deepen(price())).isEqualTo(price());
	}

	@Test
	void theStandardPlansOnePlaceGoesToWhatIsOnTheScreenNow() {
		String first = books.open(7, List.of(sbin));
		books.tick();
		FakeSocket s = sockets.getFirst();
		s.sent.clear();

		books.open(7, List.of(infy));
		books.close(first);
		books.tick();

		s.sent.remove("ping");
		assertThat(s.sent).hasSize(2);
		assertThat(s.sent.getFirst()).contains("\"subs\":-1", "NSE:SBIN-EQ");
		assertThat(s.sent.getLast()).contains("\"subs\":1", "NSE:INFY-EQ");
	}

	@Test
	void anErrorOrAMessageThatCannotBeReadStopsNothing() {
		books.open(7, List.of(sbin));
		books.tick();
		FakeSocket s = sockets.getFirst();
		s.deliver(ByteBuffer.wrap(join(bytes(4, "limit".getBytes(StandardCharsets.UTF_8)), number(5, 1))));
		s.deliver(ByteBuffer.wrap(new byte[] { 0x12, 0x7f, 1 }));
		s.deliver(message(true, SBIN, level(4, 0, 99995L, 9L, 1L), level(4, 1, 99990L, 9L, 1L), level(3, 0, 100000L, 9L, 1L),
				level(3, 1, 100005L, 9L, 1L)));
		assertThat(books.deepen(price()).bestBid().quantity()).isEqualTo(9);
	}

	@Test
	void onlyNseSharesAndDerivativesHaveIt() {
		Instrument nifty = new Instrument(1, "NSE", "NIFTY 50", "NIFTY 50", "EQ", Instrument.INDEX_SEGMENT, null, null, BigDecimal.ZERO, 0);
		Instrument crude = new Instrument(2, "MCX", "CRUDEOIL27JANFUT", "CRUDEOIL", "FUT", "MCX-FUT", null, null, BigDecimal.ONE, 1);
		assertThat(FyersDepthTicker.gives(sbin)).isTrue();
		assertThat(FyersDepthTicker.gives(nifty)).isFalse();
		assertThat(FyersDepthTicker.gives(crude)).isFalse();
		assertThat(books.open(7, List.of(nifty, crude))).isNull();
	}

	// ---------------------------------------------------------------- Fyers's messages (msg.proto)

	private static ByteBuffer message(boolean snapshot, long token, byte[]... levels) {
		byte[] feed = join(bytes(5, join(levels)), bytes(8, Long.toString(token).getBytes(StandardCharsets.US_ASCII)));
		byte[] entry = join(bytes(1, Long.toString(token).getBytes(StandardCharsets.US_ASCII)), bytes(2, feed));
		return ByteBuffer.wrap(join(number(1, 1), bytes(2, entry), number(3, snapshot ? 1 : 0)));
	}

	/** @param side 3 for asks, 4 for bids; null: not changed */
	private static byte[] level(int side, int place, Long price, Long quantity, Long orders) {
		return bytes(side, join(wrapped(1, price), wrapped(2, quantity), wrapped(3, orders), wrapped(4, (long) place)));
	}

	private static byte[] wrapped(int field, Long value) {
		return value == null ? new byte[0] : bytes(field, value == 0 ? new byte[0] : number(1, value));
	}

	private static byte[] number(int field, long value) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		varint(out, (long) field << 3);
		varint(out, value);
		return out.toByteArray();
	}

	private static byte[] bytes(int field, byte[] value) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		varint(out, (long) field << 3 | 2);
		varint(out, value.length);
		out.writeBytes(value);
		return out.toByteArray();
	}

	private static void varint(ByteArrayOutputStream out, long value) {
		long left = value;
		while ((left & ~0x7fL) != 0) {
			out.write((int) (left & 0x7f | 0x80));
			left >>>= 7;
		}
		out.write((int) left);
	}

	private static byte[] join(byte[]... parts) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		for (byte[] part : parts) {
			out.writeBytes(part);
		}
		return out.toByteArray();
	}
}
