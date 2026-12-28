package com.algotrade.orderservice.broker.port;

import java.time.Instant;
import java.util.Optional;

import com.algotrade.orderservice.broker.model.GttReport;
import com.algotrade.orderservice.broker.model.GttRequest;
import com.algotrade.orderservice.broker.model.SendResult;

/**
 * A broker that keeps GTT triggers.
 * The rules of {@link BrokerOrders} hold: never retry a send; an answer we cannot trust is
 * {@link SendResult.Unknown}. A GTT carries no tag, so after a timeout it is found by what it is
 * ({@link #findLike}).
 */
public interface GttOrders {

	/** Accepted carries the broker's GTT id. */
	SendResult placeGtt(GttRequest request);

	/** Replaces the GTT's triggers and orders; Accepted means it is changed. */
	SendResult modifyGtt(String gttId, GttRequest request);

	/** Accepted means it is deleted. Deleting one that already fired or ended is Rejected. */
	SendResult deleteGtt(long userId, String gttId);

	/**
	 * The GTT as it is now; empty if the broker never had one with that id, or says it is gone.
	 *
	 * @throws RuntimeException when the broker cannot be asked
	 */
	Optional<GttReport> findGtt(long userId, String gttId);

	/**
	 * After a send with no answer: an active GTT the broker made since {@code since} with exactly
	 * these legs, or empty.
	 *
	 * @throws RuntimeException when the broker cannot be asked
	 */
	Optional<GttReport> findLike(GttRequest request, Instant since);
}
