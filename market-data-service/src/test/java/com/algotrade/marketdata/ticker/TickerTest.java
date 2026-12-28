package com.algotrade.marketdata.ticker;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.kite.KiteFeed;
import com.algotrade.marketdata.kite.KiteTicker;
import com.algotrade.marketdata.kite.Packets;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.TickBook;
import com.algotrade.security.brokersession.BrokerSession;

/** Ticker sockets follow what is watched: opened, subscribed, re-moded, unsubscribed, reopened, closed. */
class TickerTest {

	final TestClock clock = new TestClock("2026-12-23T10:00:00");
	final Subscriptions subs = new Subscriptions(Duration.ofSeconds(30), clock);
	final TickBook book = new TickBook();
	final List<Tick> heard = new CopyOnWriteArrayList<>();
	final List<FakeSocket> sockets = new ArrayList<>();
	final List<URI> uris = new ArrayList<>();
	final AtomicReference<Optional<BrokerSession>> session = new AtomicReference<>(Optional.of(new BrokerSession("k", "t0k3n")));
	final Ticker ticker = new Ticker(new BrokerAccess(KiteFeed.BROKER, true, userId -> session.get()),
			new KiteTicker(URI.create("wss://ws.kite.test"), 3, Duration.ofSeconds(10)), subs, book, List.of(heard::add), clock,
			(uri, headers, listener) -> {
				uris.add(uri);
				FakeSocket s = new FakeSocket(listener);
				sockets.add(s);
				listener.onOpen(s);
				return CompletableFuture.completedFuture(s);
			});

	@Test
	void aWatchedInstrumentOpensASocketWithTheUsersLoginAndSubscribesIt() {
		subs.open(7, Map.of(408065L, Mode.FULL));
		ticker.tick();
		assertThat(uris).singleElement().hasToString("wss://ws.kite.test?api_key=k&access_token=t0k3n");
		FakeSocket s = sockets.getFirst();
		assertThat(s.sent).containsExactly("{\"a\":\"subscribe\",\"v\":[408065]}", "{\"a\":\"mode\",\"v\":[\"full\",[408065]]}");
		assertThat(ticker.isConnected(7)).isTrue();
		assertThat(ticker.subscribed(7)).isEqualTo(1);
		ticker.tick();
		assertThat(s.sent).hasSize(2); // nothing changed, nothing sent
	}

	@Test
	void ticksGoToTheBookAndTheListenersAndCountAsLive() {
		subs.open(7, Map.of(408065L, Mode.QUOTE));
		ticker.tick();
		assertThat(ticker.isLive(408065, Mode.QUOTE)).isFalse(); // subscribed, nothing heard yet
		sockets.getFirst().deliver(Packets.message(List.of(Packets.ltp(408065, 150000))));
		assertThat(book.get(408065)).get().extracting(e -> e.tick().lastPrice().toPlainString()).isEqualTo("1500.00");
		assertThat(heard).hasSize(1);
		assertThat(ticker.isLive(408065, Mode.QUOTE)).isTrue();
		assertThat(ticker.isLive(1, Mode.QUOTE)).isFalse();
	}

	@Test
	void changesAreSentAsTheDifference() {
		String a = subs.open(7, Map.of(1L, Mode.QUOTE, 2L, Mode.QUOTE));
		ticker.tick();
		FakeSocket s = sockets.getFirst();
		s.sent.clear();
		subs.update(a, Map.of(2L, Mode.FULL, 3L, Mode.QUOTE));
		ticker.tick();
		assertThat(s.sent).containsExactlyInAnyOrder("{\"a\":\"unsubscribe\",\"v\":[1]}", "{\"a\":\"subscribe\",\"v\":[3]}",
				"{\"a\":\"mode\",\"v\":[\"full\",[2]]}", "{\"a\":\"mode\",\"v\":[\"quote\",[3]]}");
	}

	@Test
	void moreThanASocketTakesIsCutToTheLimit() {
		subs.open(7, Map.of(1L, Mode.LTP, 2L, Mode.LTP, 3L, Mode.LTP, 4L, Mode.LTP));
		ticker.tick();
		assertThat(ticker.subscribed(7)).isEqualTo(3);
		assertThat(ticker.left().get(7L)).hasSize(1); // read from the quote API instead
	}

	@Test
	void aDroppedSocketIsReopenedAfterAPauseAndEverythingSubscribedAgain() {
		subs.open(7, Map.of(1L, Mode.QUOTE));
		ticker.tick();
		sockets.getFirst().drop();
		assertThat(ticker.isConnected(7)).isFalse();
		ticker.tick();
		assertThat(sockets).hasSize(1); // waits 2 s first
		clock.advance(Duration.ofSeconds(3));
		ticker.tick();
		assertThat(sockets).hasSize(2);
		assertThat(sockets.get(1).sent).contains("{\"a\":\"subscribe\",\"v\":[1]}");
	}

	@Test
	void aSilentSocketIsReopened() {
		subs.open(7, Map.of(1L, Mode.QUOTE));
		ticker.tick();
		clock.advance(Duration.ofSeconds(11)); // no heartbeat
		subs.touch(7, Map.of(1L, Mode.QUOTE)); // keep the want alive
		ticker.tick();
		assertThat(sockets.getFirst().aborted).isTrue();
		clock.advance(Duration.ofSeconds(3));
		ticker.tick();
		assertThat(sockets).hasSize(2);
	}

	@Test
	void withoutALoginNoSocketIsOpenedAndWhenNothingIsWatchedItCloses() {
		session.set(Optional.empty());
		String id = subs.open(7, Map.of(1L, Mode.QUOTE));
		ticker.tick();
		assertThat(sockets).isEmpty();
		session.set(Optional.of(new BrokerSession("k", "t")));
		clock.advance(Duration.ofSeconds(3));
		ticker.tick();
		assertThat(sockets).hasSize(1);
		subs.close(id);
		clock.advance(Duration.ofSeconds(31));
		ticker.tick();
		assertThat(sockets.getFirst().closed).isTrue();
		assertThat(ticker.isConnected(7)).isFalse();
	}
}
