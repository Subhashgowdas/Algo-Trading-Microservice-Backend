package com.algotrade.brokerservice.broker;

import java.net.http.HttpTimeoutException;

import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

import com.algotrade.brokerservice.exception.BrokerException;
import com.algotrade.brokerservice.exception.ErrorCode;

/**
 * Failures that mean the same at every broker. What a broker's own refusal means (its error body) is
 * for that broker's login to say.
 */
public final class BrokerFailures {

	private static final int TOO_MANY_REQUESTS = 429;

	private BrokerFailures() {}

	/**
	 * A 429 or a 5xx; null for any other status, which the broker's login maps itself.
	 *
	 * @param body the broker's answer, kept for the logs only
	 */
	public static BrokerException byStatus(String brokerCode, String what, int status, String body) {
		if (status == TOO_MANY_REQUESTS) {
			return failure(ErrorCode.RATE_LIMIT_EXCEEDED, brokerCode, what + ": too many requests", status, body);
		}
		if (status >= 500) {
			return failure(ErrorCode.BROKER_UNAVAILABLE, brokerCode, what + ": the broker answered HTTP " + status,
					status, body);
		}
		return null;
	}

	/** No answer: a timeout, no connection, or an answer that could not be read. */
	public static BrokerException noAnswer(String brokerCode, String what, RestClientException ex) {
		boolean timeout = ex instanceof ResourceAccessException && causedBy(ex, HttpTimeoutException.class);
		ErrorCode code = timeout ? ErrorCode.NETWORK_TIMEOUT : ErrorCode.BROKER_UNAVAILABLE;
		String message = timeout ? what + ": the broker did not answer in time" : what + ": the broker could not be reached";
		return BrokerException.builder(code, message).brokerCode(brokerCode).cause(ex).build();
	}

	private static BrokerException failure(ErrorCode code, String brokerCode, String message, int status, String body) {
		return BrokerException.builder(code, message)
				.brokerCode(brokerCode)
				.brokerRawMessage(body)
				.httpStatusCode(status)
				.build();
	}

	private static boolean causedBy(Throwable error, Class<? extends Throwable> type) {
		for (Throwable cause = error; cause != null; cause = cause.getCause()) {
			if (type.isInstance(cause)) {
				return true;
			}
		}
		return false;
	}
}
