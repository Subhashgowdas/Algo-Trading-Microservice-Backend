package com.algotrade.orderservice.broker.http;

import java.util.Optional;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.http.BrokerAnswers.Meaning;
import com.algotrade.orderservice.broker.http.BrokerRoute.Reply;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.orderservice.broker.model.SendResult;

/**
 * One call to a broker for a user, and what its answer means, whatever {@link BrokerRoute} it took and
 * whichever broker answered ({@link BrokerAnswers} says how that one words it).
 * <table>
 * <tr><th>Answer to a change</th><th>Result</th></tr>
 * <tr><td>success</td><td>Accepted (the caller reads the id)</td></tr>
 * <tr><td>LOGIN_ENDED</td><td>Rejected SESSION_EXPIRED: log in again</td></tr>
 * <tr><td>REFUSED, NOT_FOUND</td><td>Rejected REJECTED_BY_BROKER, with the broker's message</td></tr>
 * <tr><td>TOO_MANY_REQUESTS</td><td>Rejected RATE_LIMITED</td></tr>
 * <tr><td>UNSURE, any 5xx, timeout, reset, unreadable answer</td>
 * <td>Unknown: it may have gone through; the order manager looks it up by tag</td></tr>
 * <tr><td>nothing reached the broker (no login, gateway or session out of reach, a limit)</td>
 * <td>Rejected, with why</td></tr>
 * </table>
 */
public final class BrokerCalls {

	private static final Logger log = LoggerFactory.getLogger(BrokerCalls.class);

	private final BrokerRoute route;
	private final BrokerAnswers answers;
	private final String broker;
	private final String logIn;
	private final String logInAgain;

	public BrokerCalls(BrokerRoute route, BrokerAnswers answers) {
		this.route = route;
		this.answers = answers;
		this.broker = answers.broker();
		this.logIn = "Not logged in to " + broker + " today: log in first.";
		this.logInAgain = "The " + broker + " login has expired: log in to " + broker + " again.";
	}

	/**
	 * Sends a change (an order, a cancel, a GTT, a conversion). Never retried.
	 *
	 * @param accepted what a success means, from the broker's data
	 */
	public SendResult send(long userId, BrokerRequest request, Function<JsonNode, SendResult> accepted, String what) {
		Reply reply = route.call(userId, request);
		return reply instanceof Reply.Ok ok ? accepted.apply(ok.data()) : failure(reply, what);
	}

	/** A success that must carry the id of what was made; without one it is looked for, not trusted. */
	public static SendResult acceptedWith(JsonNode id) {
		String given = BrokerJson.text(id);
		return given == null || given.isBlank() ? new SendResult.Unknown("The broker said success without an id")
				: new SendResult.Accepted(given);
	}

	/** Refused here, before anything was sent. */
	public static SendResult notSent(IllegalArgumentException e) {
		return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Not sent: " + e.getMessage());
	}

	/** Not an id this broker gives. */
	public SendResult notAnId(String what, String id) {
		return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Not a " + broker + " " + what + " id: " + id);
	}

	/**
	 * Reads what the order manager needs to decide (the order book, a GTT, a position).
	 *
	 * @throws BrokerReadException without a login, or when the broker gives no clear answer
	 */
	public JsonNode read(long userId, BrokerRequest request, String what) {
		return switch (route.call(userId, request)) {
			case Reply.Ok ok -> ok.data();
			case Reply other -> throw unread(other, what);
		};
	}

	/** A read the broker may answer with "no such thing": empty, not an error. */
	public Optional<JsonNode> readIfFound(long userId, BrokerRequest request, String what) {
		return switch (route.call(userId, request)) {
			case Reply.Ok ok -> Optional.of(ok.data());
			case Reply.Failed f when answers.meaning(f) == Meaning.NOT_FOUND -> Optional.empty();
			case Reply other -> throw unread(other, what);
		};
	}

	/**
	 * Reads account data for a screen or the engine.
	 *
	 * @throws BrokerDataException NOT_LOGGED_IN without a login (or one the broker refused); UNAVAILABLE otherwise
	 */
	public JsonNode data(long userId, BrokerRequest request, String what) {
		return switch (route.call(userId, request)) {
			case Reply.Ok ok -> ok.data();
			case Reply.NotSent n when n.why() == ErrorCategory.SESSION_EXPIRED ->
				throw new BrokerDataException(Reason.NOT_LOGGED_IN, logIn);
			case Reply.NotSent n -> throw new BrokerDataException(Reason.UNAVAILABLE,
					broker + " was not asked for the " + what + ": " + n.detail() + ".");
			case Reply.Failed f -> throw switch (answers.meaning(f)) {
				case LOGIN_ENDED -> new BrokerDataException(Reason.NOT_LOGGED_IN, logInAgain);
				case TOO_MANY_REQUESTS -> unavailable(what, "too many requests");
				case REFUSED, NOT_FOUND, UNSURE -> unavailable(what, f.message());
			};
			case Reply.NoAnswer _ ->
				throw new BrokerDataException(Reason.UNAVAILABLE, broker + " did not answer for the " + what + ".");
		};
	}

	private BrokerDataException unavailable(String what, String why) {
		return new BrokerDataException(Reason.UNAVAILABLE, broker + " could not give the " + what + ": " + why + ".");
	}

	private static BrokerReadException unread(Reply reply, String what) {
		return new BrokerReadException(what + ": " + switch (reply) {
			case Reply.Failed f -> "HTTP " + f.httpStatus() + " " + f.code() + " " + f.message();
			case Reply.NoAnswer n -> n.detail();
			case Reply.NotSent n -> n.detail();
			case Reply.Ok _ -> "answered";
		});
	}

	private SendResult failure(Reply reply, String what) {
		if (reply instanceof Reply.NotSent notSent) {
			log.error("{} {}: not sent ({}: {})", broker, what, notSent.why(), notSent.detail());
			return new SendResult.Rejected(notSent.why(),
					notSent.why() == ErrorCategory.SESSION_EXPIRED ? logIn : "Not sent: " + notSent.detail() + ".");
		}
		if (reply instanceof Reply.NoAnswer none) {
			log.warn("{} {}: no answer ({}); it may have gone through", broker, what, none.detail());
			return new SendResult.Unknown(none.detail());
		}
		Reply.Failed failed = (Reply.Failed) reply;
		return switch (answers.meaning(failed)) {
			case TOO_MANY_REQUESTS -> {
				log.error("{} {}: too many requests ({} {})", broker, what, failed.httpStatus(), failed.code());
				yield new SendResult.Rejected(ErrorCategory.RATE_LIMITED,
						broker + " says too many requests: " + failed.message());
			}
			case LOGIN_ENDED -> new SendResult.Rejected(ErrorCategory.SESSION_EXPIRED, logInAgain);
			case REFUSED, NOT_FOUND -> new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, failed.message());
			case UNSURE -> {
				log.warn("{} {}: {} {} ({}); it may have gone through", broker, what, failed.httpStatus(), failed.code(),
						failed.message());
				yield new SendResult.Unknown(broker + ": " + failed.message());
			}
		};
	}
}
