package com.algotrade.orderservice.fyers;

import java.time.LocalTime;
import java.util.EnumSet;
import java.util.Map;

import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.FreezeHandling;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.trading.OrderType;

/** Fyers as a profile: what it offers through its API and its limits. */
final class FyersProfile {

	private FyersProfile() {}

	/** Fyers names no limit; the exchanges' own is not reached by moving a stop. */
	static final int MAX_MODIFICATIONS = 25;

	/** Placing, changing and cancelling together, from one login. */
	static final int ORDERS_PER_SECOND = 10;

	/**
	 * When Fyers squares intraday positions off, as its support page gave them from 7 December 2026: equity and
	 * derivatives 15:20; MCX 23:20 (23:45 while the US is on winter time: the earlier one is taken). It offers no
	 * currency trading now. {@code app.trading.intraday.square-off} overrides them.
	 */
	static final Map<String, LocalTime> SQUARE_OFF = Map.of(
			Exchange.NSE.name(), LocalTime.of(15, 20), Exchange.BSE.name(), LocalTime.of(15, 20),
			Exchange.NFO.name(), LocalTime.of(15, 20), Exchange.BFO.name(), LocalTime.of(15, 20),
			Exchange.MCX.name(), LocalTime.of(23, 20));

	/**
	 * Slicing above the freeze quantity (isSliceOrder) is not used: it makes several orders of one, each with an
	 * id of its own, and a plan follows one.
	 */
	static final BrokerProfile PROFILE = new BrokerProfile(FyersBroker.CODE, false, FyersBroker.CODE,
			EnumSet.allOf(OrderType.class), EnumSet.of(Variety.REGULAR, Variety.AMO, Variety.GTT),
			EnumSet.allOf(Product.class), EnumSet.of(Validity.DAY, Validity.IOC), MAX_MODIFICATIONS, ORDERS_PER_SECOND,
			FreezeHandling.REFUSE, SQUARE_OFF);
}
