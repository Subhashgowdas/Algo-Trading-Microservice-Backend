package com.algotrade.orderservice.zerodha;

import java.util.Set;

import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.http.BrokerAnswers;
import com.algotrade.orderservice.broker.http.BrokerJson;
import com.algotrade.orderservice.broker.http.BrokerRoute.Reply;

/**
 * Kite Connect v3's answers: {@code {"status":"success","data":...}} or
 * {@code {"status":"error","message":...,"error_type":...}} (kite.trade/docs/connect/v3/exceptions).
 */
final class KiteAnswers implements BrokerAnswers {

	private static final String TOKEN = "TokenException";
	private static final String INPUT = "InputException";
	private static final Set<String> NO_ANSWER = Set.of("NetworkException", "GeneralException", "DataException");

	@Override
	public String broker() {
		return BrokerProfile.name(ZerodhaBroker.CODE);
	}

	@Override
	public Reply read(int status, String body) {
		JsonNode root = BrokerJson.object(body);
		if (root == null) {
			// Not Kite's JSON (a proxy's error page, a cut-off body). A 4xx is still a refusal.
			return status >= 400 && status < 500
					? new Reply.Failed(status, null, "HTTP " + status)
					: new Reply.NoAnswer("HTTP " + status + " with an answer that is not Kite's");
		}
		if (status >= 200 && status < 300 && "success".equals(BrokerJson.text(root.path("status")))) {
			return new Reply.Ok(root.path("data"));
		}
		return new Reply.Failed(status, BrokerJson.text(root.path("error_type")),
				BrokerJson.message(root.path("message"), "HTTP " + status));
	}

	@Override
	public Meaning meaning(Reply.Failed failed) {
		String type = failed.code() == null ? "" : failed.code();
		int status = failed.httpStatus();
		if (status == 429) {
			return Meaning.TOO_MANY_REQUESTS;
		}
		if (status >= 500 || NO_ANSWER.contains(type)) {
			return Meaning.UNSURE;
		}
		if (TOKEN.equals(type)) {
			return Meaning.LOGIN_ENDED;
		}
		if (status == 404 || INPUT.equals(type)) {
			return Meaning.NOT_FOUND;
		}
		return status >= 400 ? Meaning.REFUSED : Meaning.UNSURE;
	}
}
