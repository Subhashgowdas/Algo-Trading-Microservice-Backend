package com.algotrade.orderservice.broker.port;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import com.algotrade.orderservice.broker.model.BasketMargin;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerHolding;
import com.algotrade.orderservice.broker.model.BrokerPosition;
import com.algotrade.orderservice.broker.model.MarginOrder;

/** The trader's account at one broker: money, positions, holdings and margin. */
public interface BrokerAccount {

	/**
	 * Money free for a new position in the instrument's segment (Zerodha: the segment's net margin).
	 *
	 * @throws BrokerDataException when it cannot be read
	 */
	BigDecimal availableFunds(long userId, String instrument);

	/**
	 * The positions the broker holds today, whoever placed them.
	 *
	 * @throws BrokerDataException when they cannot be read
	 */
	List<BrokerPosition> positions(long userId);

	/**
	 * The shares in the demat account.
	 *
	 * @throws BrokerDataException when they cannot be read
	 */
	List<BrokerHolding> holdings(long userId);

	/**
	 * The margin one order needs at the broker now, counting the open positions and orders (an order that
	 * hedges one needs less), or empty when the broker cannot price an order. Shares bought for delivery
	 * need their full value; intraday, futures and options sold need what the broker blocks for them.
	 *
	 * @throws BrokerDataException when it cannot be read
	 */
	Optional<BigDecimal> requiredMargin(long userId, MarginOrder order);

	/**
	 * The margin {@code orders} need together (a hedge needs less than its legs alone), or empty when
	 * the broker cannot price a basket.
	 *
	 * @throws BrokerDataException when it cannot be read
	 */
	Optional<BasketMargin> basketMargin(long userId, List<MarginOrder> orders);
}
