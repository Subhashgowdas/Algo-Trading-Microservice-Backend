package com.algotrade.marketdata.kite;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.port.InstrumentSource;

/** Kite's instrument list, read with a user's own login. */
public class KiteInstruments implements InstrumentSource {

	private final BrokerAccess access;
	private final KiteHttp http;

	public KiteInstruments(BrokerAccess access, KiteHttp http) {
		this.access = access;
		this.http = http;
	}

	@Override
	public Rows load(long userId) {
		AtomicReference<Rows> rows = new AtomicReference<>();
		access.with(userId, session -> {
			http.instruments(session, body -> rows.set(InstrumentCsv.parse(new InputStreamReader(body, StandardCharsets.UTF_8))));
			return null;
		});
		return rows.get();
	}

	@Override
	public boolean needsLogin() {
		return true;
	}
}
