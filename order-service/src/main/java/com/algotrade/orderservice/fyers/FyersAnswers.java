package com.algotrade.orderservice.fyers;

import java.util.Locale;
import java.util.Set;

import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.http.BrokerAnswers;
import com.algotrade.orderservice.broker.http.BrokerJson;
import com.algotrade.orderservice.broker.http.BrokerRoute.Reply;

/**
 * Fyers API v3's answers: {@code {"s":"ok","code":1101,"message":"...", ...}} or {@code {"s":"error","code":-99,...}}
 * (fyers.in/api-docs/v3/api/appendix/common-api-error-codes). Code 201 is "made but not acknowledged": the
 * order book says what became of it.
 */
final class FyersAnswers implements BrokerAnswers {

	private static final String IN_TRANSIT = "201";
	/** The token expired, is invalid, or was not taken. */
	private static final Set<String> LOGIN = Set.of("-8", "-15", "-16", "-17");
	private static final Set<String> TOO_MANY = Set.of("-360", "-429");
	/** No such order; no such position. */
	private static final Set<String> NO_SUCH = Set.of("-51", "-53");
	/** Fyers's words when it failed itself: they come with the code of a refusal, but nothing was decided. */
	private static final String FAILED_ITSELF = "something went wrong";

	@Override
	public String broker() {
		return BrokerProfile.name(FyersBroker.CODE);
	}

	@Override
	public Reply read(int status, String body) {
		JsonNode root = BrokerJson.object(body);
		if (root == null) {
			return status >= 400 && status < 500
					? new Reply.Failed(status, null, "HTTP " + status)
					: new Reply.NoAnswer("HTTP " + status + " with an answer that is not Fyers's");
		}
		String code = BrokerJson.text(root.path("code"));
		String message = BrokerJson.message(root.path("message"), "HTTP " + status);
		if (status >= 200 && status < 300 && "ok".equals(BrokerJson.text(root.path("s")))) {
			return IN_TRANSIT.equals(code) ? new Reply.NoAnswer("made but not acknowledged (" + message + ")")
					: new Reply.Ok(root);
		}
		return new Reply.Failed(status, code, message);
	}

	@Override
	public Meaning meaning(Reply.Failed failed) {
		String code = failed.code() == null ? "" : failed.code();
		int status = failed.httpStatus();
		if (status == 429 || TOO_MANY.contains(code)) {
			return Meaning.TOO_MANY_REQUESTS;
		}
		if (status >= 500 || failed.message().toLowerCase(Locale.ROOT).contains(FAILED_ITSELF)) {
			return Meaning.UNSURE;
		}
		if (status == 401 || LOGIN.contains(code)) {
			return Meaning.LOGIN_ENDED;
		}
		if (status == 404 || NO_SUCH.contains(code)) {
			return Meaning.NOT_FOUND;
		}
		return status >= 400 || code.startsWith("-") ? Meaning.REFUSED : Meaning.UNSURE;
	}
}
