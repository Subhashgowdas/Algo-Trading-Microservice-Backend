package com.algotrade.orderservice.broker.port;

import java.util.Optional;

import com.algotrade.orderservice.broker.model.ConvertRequest;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;

/** A broker that re-books an open position in another product (Zerodha: MIS to CNC or NRML). */
public interface PositionConversion {

	/**
	 * Re-books the position (no trade). Same rules as a send: never retried; an answer that cannot be
	 * trusted is Unknown, then {@link #positionQuantity} tells.
	 */
	SendResult convert(ConvertRequest request);

	/**
	 * The broker's net quantity of the instrument in {@code product} now (0: none); empty when this
	 * broker cannot say.
	 *
	 * @throws RuntimeException when the broker cannot be asked
	 */
	Optional<Integer> positionQuantity(long userId, String instrument, Product product);
}
