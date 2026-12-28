package com.algotrade.orderservice.zerodha;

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

/** Zerodha as a profile: what it offers and its limits. */
final class ZerodhaProfile {

	private ZerodhaProfile() {}

	/** Kite allows an order to be changed this many times. */
	static final int MAX_MODIFICATIONS = 25;
	/** Kite takes this many orders a second from one login. */
	static final int ORDERS_PER_SECOND = 10;

	/**
	 * When Zerodha squares intraday (MIS) positions off, as its bulletin gave them on 21 December
	 * 2026: equity 15:25, equity and index derivatives 15:26, currency 16:45. MCX closes at 23:30 or
	 * 23:55 by the season; its square-off is taken as 23:30 (set by the owner on 22 December 2026).
	 * Zerodha may move them on volatile days: {@code app.trading.intraday.square-off} overrides them.
	 */
	static final Map<String, LocalTime> SQUARE_OFF = Map.of(
			Exchange.NSE.name(), LocalTime.of(15, 25), Exchange.BSE.name(), LocalTime.of(15, 25),
			Exchange.NFO.name(), LocalTime.of(15, 26), Exchange.BFO.name(), LocalTime.of(15, 26),
			Exchange.CDS.name(), LocalTime.of(16, 45), Exchange.BCD.name(), LocalTime.of(16, 45),
			Exchange.MCX.name(), LocalTime.of(23, 30));

	static final BrokerProfile PROFILE = new BrokerProfile(ZerodhaBroker.CODE, false, ZerodhaBroker.CODE,
			EnumSet.allOf(OrderType.class), EnumSet.allOf(Variety.class), EnumSet.allOf(Product.class),
			EnumSet.allOf(Validity.class), MAX_MODIFICATIONS, ORDERS_PER_SECOND, FreezeHandling.REFUSE, SQUARE_OFF);
}
