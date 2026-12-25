package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.config.IntradayProperties;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Intraday;
import com.algotrade.orderservice.discipline.Side;

/**
 * Intraday (MIS) plans: entries only while there is time, and AlgoTrade closes them before the
 * broker squares them off (which would also cancel their stop and target).
 */
class IntradayTest {

	static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	static final EntryChoices MIS = new EntryChoices(Product.MIS, null, null, null, null);

	private final ScriptedBroker broker = new ScriptedBroker();
	private final TradingHarness h = new TradingHarness(broker);
	private final IntradayHours hours = new IntradayHours(new IntradayProperties(null, Duration.ofMinutes(10),
			Duration.ofMinutes(15)), h.registry, new TradingProperties(IST));
	private final IntradayExits exits;

	{
		broker.listener = h.manager;
		exits = new IntradayExits(h.manager, planRepository(), hours, h.clock);
	}

	private TradePlanRepository planRepository() {
		return h.planRepository();
	}

	static Instant ist(String time) {
		return java.time.LocalDateTime.parse("2026-12-17T" + time).atZone(IST).toInstant();
	}

	void at(String time) {
		h.clock.advance(Duration.between(h.clock.instant(), ist(time)));
	}

	@Test
	void todaysTimesComeFromTheExchangesSquareOff() {
		assertThat(hours.on(ScriptedBroker.CODE, "NSE:INFY", ist("10:30:00"))).contains(
				new Intraday(ist("15:00:00"), ist("15:15:00"), ist("15:25:00")));
		assertThat(hours.on(ScriptedBroker.CODE, "NFO:NIFTY26DEC24000CE", ist("10:30:00")).map(Intraday::squareOffAt))
				.contains(ist("15:26:00"));
		assertThat(hours.on(ScriptedBroker.CODE, "MCX:CRUDEOIL26JANFUT", ist("10:30:00")).map(Intraday::exitAt)).contains(ist("23:20:00"));
		assertThat(hours.on(ScriptedBroker.CODE, "XYZ:ABC", ist("10:30:00"))).isEmpty();
		assertThat(new IntradayHours(new IntradayProperties(Map.of("NSE", java.time.LocalTime.of(15, 20)),
				Duration.ofMinutes(5), Duration.ZERO), h.registry, new TradingProperties(IST))
				.on(ScriptedBroker.CODE, "NSE:INFY", ist("10:30:00")))
				.contains(new Intraday(ist("15:15:00"), ist("15:15:00"), ist("15:20:00")));
	}

	@Test
	void anOpenIntradayPositionIsClosedAtOurExitTimeNotBefore() {
		long id = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.MARKET, "100", "98", "104", 10, null, MIS);
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);

		at("15:14:59");
		exits.tick();
		assertThat(h.plan(id).isExitRequested()).isFalse();

		at("15:15:00");
		exits.tick();
		exits.tick();
		assertThat(h.plan(id).isExitRequested()).isTrue();
		assertThat(h.order(id, OrderRole.STOP).getStatus()).isEqualTo(OrderStatus.CANCELLED);
		BrokerOrder exit = h.order(id, OrderRole.EXIT);
		assertThat(exit.getProduct()).isEqualTo(Product.MIS);
		assertThat(h.ordersOf(id).stream().filter(o -> o.getRole() == OrderRole.EXIT)).hasSize(1);

		broker.fill(exit.getTag(), "101");
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CLOSED);
		assertThat(h.plan(id).getExitReason()).isEqualTo(ExitReason.SQUARE_OFF);
		assertThat(h.eventTypes(id)).contains("EXIT_REQUESTED");
	}

	@Test
	void aWaitingIntradayEntryIsCancelledAtOurExitTime() {
		long id = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.LIMIT, "99", "97", "105", 10, null, MIS);

		at("15:15:00");
		exits.tick();

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CANCELLED);
		assertThat(broker.cancels).hasSize(1);
	}

	@Test
	void deliveryPlansAreLeftAlone() {
		long id = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.LIMIT, "99", "97", "105", 10, null);

		at("15:20:00");
		exits.tick();

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.PENDING_ENTRY);
		assertThat(broker.cancels).isEmpty();
	}

	@Test
	void aRefusedExitIsTriedAgainAMinuteLater() {
		long id = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.MARKET, "100", "98", "104", 10, null, MIS);
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");
		at("15:15:00");
		broker.then(ScriptedBroker.Next.REJECT); // the exit
		exits.tick();
		assertThat(h.plan(id).isExitRequested()).isFalse(); // refused: stop and target placed again

		at("15:15:30");
		exits.tick();
		assertThat(h.plan(id).isExitRequested()).isFalse();

		at("15:16:00");
		exits.tick();
		assertThat(h.plan(id).isExitRequested()).isTrue();
	}
}
