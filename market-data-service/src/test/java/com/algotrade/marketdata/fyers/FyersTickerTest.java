package com.algotrade.marketdata.fyers;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.config.TestSettings;
import com.algotrade.marketdata.ticker.FakeSocket;
import com.algotrade.marketdata.ticker.Subscriptions;
import com.algotrade.marketdata.ticker.Ticker;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.TickBook;
import com.algotrade.security.brokersession.BrokerSession;

/** Fyers's price socket, message by message; the bytes are those of Fyers's own client. */
class FyersTickerTest {

	static final long SBIN = 10100000003045L;
	static final long NIFTY = 101000000026000L;
	static final long FUTURE = 101126122958875L;
	static final int NONE = Integer.MIN_VALUE;

	final TestClock clock = new TestClock("2026-12-23T10:00:00");
	final Subscriptions subs = new Subscriptions(Duration.ofSeconds(30), clock);
	final TickBook book = new TickBook();
	final List<FakeSocket> sockets = new ArrayList<>();
	final MarketDataProperties.Fyers settings = TestSettings.with(Map.of("app.fyers.standard.streamed", "3", "app.fyers.source", "test")).fyers();
	final Ticker ticker = new Ticker(new BrokerAccess(FyersFeed.BROKER, true, u -> Optional.of(new BrokerSession("APP-100", "tok"))),
			new FyersTicker(settings, token -> token == NIFTY ? "Nifty 50" : null, session -> settings.standard()), subs, book, List.of(),
			clock, (uri, headers, listener) -> {
				FakeSocket s = new FakeSocket(listener);
				sockets.add(s);
				listener.onOpen(s);
				return CompletableFuture.completedFuture(s);
			});

	private FakeSocket loggedIn(Map<Long, Mode> watched) {
		subs.open(7, watched);
		ticker.tick();
		FakeSocket s = sockets.getLast();
		s.deliver(FyersPackets.login(true, 2));
		return s;
	}

	/** A share's 21 values: last 1092.50, close 1080, and what is said of each. */
	private static byte[] sbin(int id) {
		return FyersPackets.snapshot(id, "sf|nse_cm|3045", 1, 2, 109250, 1_500_000, (int) TestClock.ist("2026-12-23T09:59:58").getEpochSecond(),
				(int) TestClock.ist("2026-12-23T09:59:59").getEpochSecond(), 40, 60, 109245, 109255, 5, 9000, 8000, 109000, 0, 107500, 109900,
				NONE, NONE, NONE, NONE, 108200, 108000);
	}

	private static List<String> topics(byte[] message) {
		ByteBuffer in = ByteBuffer.wrap(message).position(7);
		int count = in.getShort();
		List<String> names = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			byte[] name = new byte[in.get()];
			in.get(name);
			names.add(new String(name, StandardCharsets.US_ASCII));
		}
		return names;
	}

	@Test
	void theMessagesAreByteForByteThoseOfFyersOwnClient() {
		HexFormat hex = HexFormat.of();
		assertThat(hex.formatHex(FyersWire.login("A:t", "sdk"))).isEqualTo("0016" + "01" + "04" + "010003" + "413a74" + "02000150" + "03000101" + "040003" + "73646b");
		assertThat(hex.formatHex(FyersWire.fullPrices())).isEqualTo("0000" + "0c" + "02" + "010008" + "0000000000000800" + "02000146");
		assertThat(hex.formatHex(FyersWire.topics(FyersWire.SUBSCRIBE, List.of("a|1"), 3, "sdk")))
				.isEqualTo("001e" + "04" + "02" + "010006" + "0001" + "03617c31" + "0200010b");
		assertThat(hex.formatHex(FyersWire.acknowledge(258))).isEqualTo("0009" + "03" + "01" + "010004" + "00000102");
		assertThat(hex.formatHex(FyersWire.heartbeat())).isEqualTo("00010b");
	}

	@Test
	void nothingIsSubscribedBeforeFyersHasTakenTheLogin() {
		subs.open(7, Map.of(SBIN, Mode.QUOTE));
		ticker.tick();
		FakeSocket s = sockets.getFirst();
		assertThat(s.bytes).extracting(b -> b.length < 3 ? 0 : b[2]).startsWith((byte) 1, (byte) 12).doesNotContain((byte) 4);
		assertThat(ticker.isConnected(7)).isFalse();
		s.deliver(FyersPackets.login(true, 0));
		assertThat(ticker.isConnected(7)).isTrue();
		assertThat(topics(s.bytes.getLast())).containsExactly("sf|nse_cm|3045");
	}

	@Test
	void aRefusedLoginClosesTheSocketAndIsTriedAgainLater() {
		subs.open(7, Map.of(SBIN, Mode.QUOTE));
		ticker.tick();
		sockets.getFirst().deliver(FyersPackets.login(false, 0));
		assertThat(ticker.isConnected(7)).isFalse();
		ticker.tick();
		assertThat(sockets).hasSize(1);
		clock.advance(Duration.ofSeconds(3));
		ticker.tick();
		assertThat(sockets).hasSize(2);
	}

	@Test
	void aSnapshotAndItsUpdatesAreTicks() {
		FakeSocket s = loggedIn(Map.of(SBIN, Mode.QUOTE));
		s.deliver(FyersPackets.prices(1, List.of(sbin(9))));
		Tick t = book.get(SBIN).orElseThrow().tick();
		assertThat(t.lastPrice()).isEqualByComparingTo("1092.5");
		assertThat(t.close()).isEqualByComparingTo("1080");
		assertThat(t.open()).isEqualByComparingTo("1082");
		assertThat(t.high()).isEqualByComparingTo("1099");
		assertThat(t.low()).isEqualByComparingTo("1075");
		assertThat(t.volume()).isEqualTo(1_500_000);
		assertThat(t.lastTradeTime()).isEqualTo(TestClock.ist("2026-12-23T09:59:58"));
		assertThat(t.bestBid().price()).isEqualByComparingTo("1092.45");
		assertThat(t.bestBid().quantity()).isEqualTo(40);
		assertThat(t.oi()).isNull();
		assertThat(ticker.isLive(SBIN, Mode.QUOTE)).isTrue();

		s.deliver(FyersPackets.prices(2, List.of(FyersPackets.update(9, 109300, 1_500_100, NONE, NONE, NONE, NONE, NONE, NONE, 100))));
		t = book.get(SBIN).orElseThrow().tick();
		assertThat(t.lastPrice()).isEqualByComparingTo("1093");
		assertThat(t.volume()).isEqualTo(1_500_100);
		assertThat(t.close()).isEqualByComparingTo("1080"); // not in the update: as it was
	}

	@Test
	void everySoManyPriceMessagesAreAcknowledged() {
		FakeSocket s = loggedIn(Map.of(SBIN, Mode.QUOTE)); // every second one, says the login
		int before = s.bytes.size();
		s.deliver(FyersPackets.prices(41, List.of(sbin(9))));
		assertThat(s.bytes).hasSize(before);
		s.deliver(FyersPackets.prices(42, List.of(FyersPackets.update(9, 109300))));
		assertThat(HexFormat.of().formatHex(s.bytes.getLast())).isEqualTo("000903010100040000002a");
	}

	@Test
	void anIndexGoesByItsNameAndAFutureWithDepthIsTwoTopics() {
		FakeSocket s = loggedIn(new java.util.LinkedHashMap<>(Map.of(NIFTY, Mode.QUOTE)));
		assertThat(topics(s.bytes.getLast())).containsExactly("if|nse_cm|Nifty 50");
		s.deliver(FyersPackets.prices(1, List.of(FyersPackets.snapshot(1, "if|nse_cm|Nifty 50", 1, 2, 2530040, 2528040,
				(int) TestClock.ist("2026-12-23T09:59:59").getEpochSecond(), 2540000, 2520000, 2529000))));
		Tick t = book.get(NIFTY).orElseThrow().tick();
		assertThat(t.lastPrice()).isEqualByComparingTo("25300.4");
		assertThat(t.close()).isEqualByComparingTo("25280.4");
		assertThat(t.high()).isEqualByComparingTo("25400");
		assertThat(t.volume()).isNull();

		subs.open(7, Map.of(FUTURE, Mode.FULL));
		ticker.tick();
		assertThat(topics(s.bytes.stream().filter(b -> b.length > 2 && b[2] == 4).toList().getLast()))
				.containsExactlyInAnyOrder("sf|nse_fo|58875", "dp|nse_fo|58875");
	}

	@Test
	void depthComesOnItsOwnAndLeavesThePriceAsItWas() {
		FakeSocket s = loggedIn(Map.of(FUTURE, Mode.FULL));
		int[] price = new int[21];
		java.util.Arrays.fill(price, NONE);
		price[0] = 2531000;
		price[12] = 8_544_700;
		int[] depth = new int[30];
		for (int i = 0; i < 5; i++) {
			depth[i] = 2530990 - i * 10; // bids
			depth[i + 5] = 2531010 + i * 10; // asks
			depth[i + 10] = 65 * (i + 1);
			depth[i + 15] = 130;
			depth[i + 20] = i + 1;
			depth[i + 25] = 2;
		}
		s.deliver(FyersPackets.prices(1, List.of(FyersPackets.snapshot(3, "sf|nse_fo|58875", 1, 2, price),
				FyersPackets.snapshot(4, "dp|nse_fo|58875", 1, 2, depth))));
		Tick t = book.get(FUTURE).orElseThrow().tick();
		assertThat(t.lastPrice()).isEqualByComparingTo("25310");
		assertThat(t.oi()).isEqualTo(8_544_700);
		assertThat(t.mode()).isEqualTo(Mode.FULL);
		assertThat(t.bids()).hasSize(5);
		assertThat(t.bids().get(1).price()).isEqualByComparingTo("25309.8");
		assertThat(t.bids().get(1).quantity()).isEqualTo(130);
		assertThat(t.bids().get(1).orders()).isEqualTo(2);
		assertThat(t.asks().getLast().price()).isEqualByComparingTo("25310.5");

		s.deliver(FyersPackets.prices(2, List.of(FyersPackets.update(3, 2532000))));
		t = book.get(FUTURE).orElseThrow().tick();
		assertThat(t.lastPrice()).isEqualByComparingTo("25320");
		assertThat(t.bids()).hasSize(5);
	}

	@Test
	void whatThePlanDoesNotStreamIsLeftForTheQuoteApi() {
		loggedIn(Map.of(SBIN, Mode.QUOTE, SBIN + 1, Mode.QUOTE, SBIN + 2, Mode.QUOTE, SBIN + 3, Mode.QUOTE));
		assertThat(ticker.subscribed(7)).isEqualTo(3);
		assertThat(ticker.left().get(7L)).hasSize(1);
	}

	@Test
	void anInstrumentNobodyWatchesIsUnsubscribedAndItsLatePricesAreDropped() {
		String page = subs.open(7, Map.of(SBIN, Mode.QUOTE));
		subs.open(7, Map.of(NIFTY, Mode.QUOTE));
		ticker.tick();
		FakeSocket s = sockets.getFirst();
		s.deliver(FyersPackets.login(true, 0));
		subs.close(page);
		clock.advance(Duration.ofSeconds(29));
		s.deliver(FyersPackets.prices(1, List.of())); // still talking
		clock.advance(Duration.ofSeconds(2));
		ticker.tick();
		assertThat(topics(s.bytes.stream().filter(b -> b.length > 2 && b[2] == 5).findFirst().orElseThrow())).containsExactly("sf|nse_cm|3045");
		s.deliver(FyersPackets.prices(2, List.of(sbin(9))));
		assertThat(book.get(SBIN)).isEmpty();
	}

	@Test
	void aCutOffOrUnknownMessageIsNoTrouble() {
		FakeSocket s = loggedIn(Map.of(SBIN, Mode.QUOTE));
		byte[] whole = FyersPackets.prices(1, List.of(sbin(9), sbin(10))).array();
		for (int length = 0; length < whole.length; length += 7) {
			s.deliver(ByteBuffer.wrap(java.util.Arrays.copyOf(whole, length)));
		}
		s.deliver(ByteBuffer.wrap(new byte[] { 0, 4, 99, 1, 2, 3 }));
		s.deliver(FyersPackets.prices(2, List.of(sbin(9))));
		assertThat(book.get(SBIN)).isPresent();
		assertThat(s.aborted).isFalse();
	}

	@Test
	void theSocketIsKeptAliveEveryTenSeconds() {
		FakeSocket s = loggedIn(Map.of(SBIN, Mode.QUOTE));
		ticker.tick();
		int before = s.bytes.size();
		ticker.tick();
		assertThat(s.bytes).hasSize(before);
		clock.advance(Duration.ofSeconds(10));
		ticker.tick();
		assertThat(s.bytes.subList(before, s.bytes.size())).extracting(b -> HexFormat.of().formatHex(b)).containsExactly("00010b", "");
	}
}
