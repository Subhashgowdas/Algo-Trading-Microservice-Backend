package com.algotrade.orderservice.broker.zerodha;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.InstrumentSource;
import com.algotrade.orderservice.broker.ListedInstrument;
import com.algotrade.orderservice.broker.zerodha.KiteClient.Reply;

/**
 * Kite's instrument list: {@code GET /instruments}, every instrument tradable today as one CSV
 * (about 100,000 rows, a few MB gzipped). Kite builds it once a day before the market opens, so
 * it is asked for once a day, not per search.
 */
public class ZerodhaInstruments implements InstrumentSource {

	private static final Logger log = LoggerFactory.getLogger(ZerodhaInstruments.class);

	private final KiteClient kite;
	private final KiteSessions sessions;

	public ZerodhaInstruments(ZerodhaProperties properties, KiteSessions sessions) {
		this.kite = new KiteClient(properties);
		this.sessions = sessions;
	}

	@Override
	public String code() {
		return ZerodhaBroker.CODE;
	}

	@Override
	public List<ListedInstrument> download(long userId) {
		Optional<KiteSession> session;
		try {
			session = sessions.find(userId);
		} catch (RuntimeException e) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "The Zerodha session could not be read: " + e.getMessage());
		}
		if (session.isEmpty()) {
			throw new BrokerDataException(Reason.NOT_LOGGED_IN,
					"Log in to Zerodha today to load the instrument list.");
		}
		AtomicReference<KiteInstrumentCsv.Parsed> parsed = new AtomicReference<>();
		Reply reply = kite.download(session.get(), "/instruments",
				body -> parsed.set(KiteInstrumentCsv.parse(new InputStreamReader(body, StandardCharsets.UTF_8))));
		if (reply instanceof Reply.Ok) {
			KiteInstrumentCsv.Parsed list = parsed.get();
			log.info("Zerodha instrument list read: {} instruments, {} left out", list.rows().size(), list.skipped());
			return list.rows();
		}
		if (reply instanceof Reply.Failed failed) {
			if ("TokenException".equals(failed.errorType())) {
				sessions.forget(userId);
				throw new BrokerDataException(Reason.NOT_LOGGED_IN,
						"The Zerodha login has expired: log in to Zerodha again to load the instrument list.");
			}
			throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha refused the instrument list: "
					+ (failed.httpStatus() == 429 ? "too many requests" : failed.message()) + ".");
		}
		throw new BrokerDataException(Reason.UNAVAILABLE,
				"Zerodha's instrument list did not arrive (" + ((Reply.NoAnswer) reply).detail() + ").");
	}
}
