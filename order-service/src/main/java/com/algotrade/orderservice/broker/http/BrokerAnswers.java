package com.algotrade.orderservice.broker.http;

import com.algotrade.orderservice.broker.http.BrokerRoute.Reply;

/** How one broker words its answers: the only thing about a call that differs between brokers. */
public interface BrokerAnswers {

	/** What an error means for what was asked. */
	enum Meaning {
		/** The login has ended or was not taken: log in again. */
		LOGIN_ENDED,
		TOO_MANY_REQUESTS,
		/** A clear no: nothing was done. */
		REFUSED,
		/** The thing asked about does not exist: for a change, a refusal. */
		NOT_FOUND,
		/** It may have been done all the same. */
		UNSURE
	}

	/** The broker as messages name it. */
	String broker();

	/** An answer that arrived whole. */
	Reply read(int httpStatus, String body);

	Meaning meaning(Reply.Failed failed);
}
