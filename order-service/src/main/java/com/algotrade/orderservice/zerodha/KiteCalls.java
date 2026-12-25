package com.algotrade.orderservice.zerodha;

import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.zerodha.KiteRoute.Reply;

/**
 * One Kite call for a user, and what its answer means: the one place Kite's answers are mapped
 * (kite.trade/docs/connect/v3/exceptions), whatever {@link KiteRoute} the call took.
 * <table>
 * <tr><th>Kite</th><th>Result</th></tr>
 * <tr><td>success</td><td>Accepted (the caller reads the id)</td></tr>
 * <tr><td>TokenException (403)</td><td>Rejected SESSION_EXPIRED: log in to Zerodha again</td></tr>
 * <tr><td>InputException, OrderException, MarginException, PermissionException, UserException, any other 4xx</td>
 * <td>Rejected REJECTED_BY_BROKER, with Kite's message</td></tr>
 * <tr><td>429</td><td>Rejected RATE_LIMITED</td></tr>
 * <tr><td>NetworkException, GeneralException, DataException, any 5xx, timeout, reset, unreadable answer</td>
 * <td>Unknown: it may have gone through; the order manager looks it up by tag</td></tr>
 * <tr><td>nothing reached Kite (no login, gateway or session out of reach, a limit)</td>
 * <td>Rejected, with why</td></tr>
 * </table>
 */
final class KiteCalls {

	private static final Logger log = LoggerFactory.getLogger(KiteCalls.class);
	private static final Set<String> REFUSALS = Set.of(Kite.INPUT_EXCEPTION, "OrderException", "MarginException",
			"PermissionException", "UserException");
	private static final Set<String> NO_ANSWER = Set.of("NetworkException", "GeneralException", "DataException");
	private static final String LOG_IN = "Not logged in to Zerodha today: log in first.";
	private static final String LOG_IN_AGAIN = "The Zerodha login has expired: log in to Zerodha again.";

	private final KiteRoute route;

	KiteCalls(KiteRoute route) {
		this.route = route;
	}

	/**
	 * Sends a change (an order, a cancel, a GTT, a conversion). Never retried.
	 *
	 * @param accepted what a success means, from Kite's data
	 */
	SendResult send(long userId, KiteRequest request, Function<JsonNode, SendResult> accepted, String what) {
		Reply reply = route.call(userId, request);
		return reply instanceof Reply.Ok ok ? accepted.apply(ok.data()) : failure(reply, what);
	}

	/**
	 * Reads what the order manager needs to decide (the order book, a GTT, a position).
	 *
	 * @throws KiteException without a login, or when Kite gives no clear answer
	 */
	JsonNode read(long userId, KiteRequest request, String what) {
		return switch (route.call(userId, request)) {
			case Reply.Ok ok -> ok.data();
			case Reply other -> throw unread(other, what);
		};
	}

	/** A GTT read that Kite answered with "no such GTT" (404 or InputException): empty, not an error. */
	Optional<JsonNode> readIfFound(long userId, KiteRequest request, String what) {
		return switch (route.call(userId, request)) {
			case Reply.Ok ok -> Optional.of(ok.data());
			case Reply.Failed f when f.httpStatus() == 404 || Kite.INPUT_EXCEPTION.equals(f.errorType()) -> Optional.empty();
			case Reply other -> throw unread(other, what);
		};
	}

	/**
	 * Reads account data for a screen or the engine.
	 *
	 * @throws BrokerDataException NOT_LOGGED_IN without a login (or one Kite refused); UNAVAILABLE otherwise
	 */
	JsonNode data(long userId, KiteRequest request, String what) {
		return switch (route.call(userId, request)) {
			case Reply.Ok ok -> ok.data();
			case Reply.NotSent n when n.why() == ErrorCategory.SESSION_EXPIRED ->
				throw new BrokerDataException(Reason.NOT_LOGGED_IN, LOG_IN);
			case Reply.NotSent n -> throw new BrokerDataException(Reason.UNAVAILABLE,
					"Zerodha was not asked for the " + what + ": " + n.detail() + ".");
			case Reply.Failed f when Kite.TOKEN_EXCEPTION.equals(f.errorType()) ->
				throw new BrokerDataException(Reason.NOT_LOGGED_IN, LOG_IN_AGAIN);
			case Reply.Failed f -> throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha could not give the " + what
					+ ": " + (f.httpStatus() == 429 ? "too many requests" : f.message()) + ".");
			case Reply.NoAnswer _ ->
				throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha did not answer for the " + what + ".");
		};
	}

	private static KiteException unread(Reply reply, String what) {
		return new KiteException(what + ": " + switch (reply) {
			case Reply.Failed f -> "HTTP " + f.httpStatus() + " " + f.errorType() + " " + f.message();
			case Reply.NoAnswer n -> n.detail();
			case Reply.NotSent n -> n.detail();
			case Reply.Ok _ -> "answered";
		});
	}

	private static SendResult failure(Reply reply, String what) {
		if (reply instanceof Reply.NotSent notSent) {
			log.error("Kite {}: not sent ({}: {})", what, notSent.why(), notSent.detail());
			return new SendResult.Rejected(notSent.why(),
					notSent.why() == ErrorCategory.SESSION_EXPIRED ? LOG_IN : "Not sent: " + notSent.detail() + ".");
		}
		if (reply instanceof Reply.NoAnswer none) {
			log.warn("Kite {}: no answer ({}); it may have gone through", what, none.detail());
			return new SendResult.Unknown(none.detail());
		}
		Reply.Failed failed = (Reply.Failed) reply;
		String type = failed.errorType();
		if (failed.httpStatus() == 429) {
			log.error("Kite {}: rate limited (429)", what);
			return new SendResult.Rejected(ErrorCategory.RATE_LIMITED, "Zerodha says too many requests: " + failed.message());
		}
		if (failed.httpStatus() >= 500 || (type != null && NO_ANSWER.contains(type))) {
			log.warn("Kite {}: {} {} ({}); it may have gone through", what, failed.httpStatus(), type, failed.message());
			return new SendResult.Unknown("Zerodha: " + failed.message());
		}
		if (Kite.TOKEN_EXCEPTION.equals(type)) {
			return new SendResult.Rejected(ErrorCategory.SESSION_EXPIRED, LOG_IN_AGAIN);
		}
		if ((type != null && REFUSALS.contains(type)) || failed.httpStatus() >= 400) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, failed.message());
		}
		log.warn("Kite {}: unexpected answer {} {} ({})", what, failed.httpStatus(), type, failed.message());
		return new SendResult.Unknown("Zerodha: " + failed.message());
	}
}
