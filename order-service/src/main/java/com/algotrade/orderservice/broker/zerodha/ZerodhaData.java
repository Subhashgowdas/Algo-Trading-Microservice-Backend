package com.algotrade.orderservice.broker.zerodha;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.algotrade.orderservice.broker.BrokerData;
import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.zerodha.KiteClient.Reply;
import com.algotrade.orderservice.discipline.Quote;

import tools.jackson.databind.JsonNode;

/**
 * Prices and funds from Kite, for the discipline engine.
 * <ul>
 *   <li>Price: {@code GET /quote/ltp?i=NSE:INFY}, the last traded price as of the call. Kept for
 *       {@link #QUOTE_FOR}, because Kite allows one quote request a second and the order ticket
 *       asks the engine as the trader types.</li>
 *   <li>Funds: {@code GET /user/margins/equity} (MCX: {@code commodity}), the segment's {@code net}:
 *       what is free after everything already used. Kept for {@link #FUNDS_FOR}.</li>
 * </ul>
 * No session, or one Kite refuses: NOT_LOGGED_IN. Anything else that is not a clear answer:
 * UNAVAILABLE. Never a made-up number.
 */
public class ZerodhaData implements BrokerData {

	static final Duration QUOTE_FOR = Duration.ofSeconds(1);
	static final Duration FUNDS_FOR = Duration.ofSeconds(2);

	private record Kept<T>(T value, Instant until) {}

	private final KiteClient kite;
	private final KiteSessions sessions;
	private final Clock clock;
	private final Map<String, Kept<Optional<Quote>>> quotes = new ConcurrentHashMap<>();
	private final Map<String, Kept<BigDecimal>> funds = new ConcurrentHashMap<>();

	public ZerodhaData(ZerodhaProperties properties, KiteSessions sessions, Clock clock) {
		this.kite = new KiteClient(properties);
		this.sessions = sessions;
		this.clock = clock;
	}

	@Override
	public String code() {
		return ZerodhaBroker.CODE;
	}

	@Override
	public Optional<Quote> quote(long userId, String instrument) {
		Instant now = clock.instant();
		Kept<Optional<Quote>> kept = quotes.get(instrument);
		if (kept != null && now.isBefore(kept.until())) {
			return kept.value();
		}
		JsonNode data = call(userId, session -> kite.get(session, "/quote/ltp", "i", instrument), "price of " + instrument);
		JsonNode entry = data.path(instrument);
		Optional<Quote> quote = Optional.empty();
		if (entry.isObject()) {
			BigDecimal last = positive(entry.path("last_price"));
			if (last == null) {
				throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha gave no usable price for " + instrument + ".");
			}
			quote = Optional.of(new Quote(instrument, last, now));
		}
		quotes.put(instrument, new Kept<>(quote, now.plus(QUOTE_FOR)));
		return quote;
	}

	@Override
	public BigDecimal availableFunds(long userId, String instrument) {
		String segment = instrument != null && instrument.startsWith("MCX:") ? "commodity" : "equity";
		String key = userId + "/" + segment;
		Instant now = clock.instant();
		Kept<BigDecimal> kept = funds.get(key);
		if (kept != null && now.isBefore(kept.until())) {
			return kept.value();
		}
		JsonNode data = call(userId, session -> kite.get(session, "/user/margins/" + segment), segment + " funds");
		JsonNode net = data.path("net");
		if (!net.isNumber()) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha gave no " + segment + " funds.");
		}
		BigDecimal value = new BigDecimal(net.asString());
		funds.put(key, new Kept<>(value, now.plus(FUNDS_FOR)));
		return value;
	}

	private JsonNode call(long userId, java.util.function.Function<KiteSession, Reply> request, String what) {
		Optional<KiteSession> session;
		try {
			session = sessions.find(userId);
		} catch (RuntimeException e) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "The Zerodha session could not be read: " + e.getMessage());
		}
		if (session.isEmpty()) {
			throw new BrokerDataException(Reason.NOT_LOGGED_IN, "Not logged in to Zerodha today: log in first.");
		}
		Reply reply = request.apply(session.get());
		if (reply instanceof Reply.Ok ok) {
			return ok.data();
		}
		if (reply instanceof Reply.Failed failed) {
			if ("TokenException".equals(failed.errorType())) {
				sessions.forget(userId);
				throw new BrokerDataException(Reason.NOT_LOGGED_IN,
						"The Zerodha login has expired: log in to Zerodha again.");
			}
			throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha could not give the " + what + ": "
					+ (failed.httpStatus() == 429 ? "too many requests" : failed.message()) + ".");
		}
		throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha did not answer for the " + what + ".");
	}

	private static BigDecimal positive(JsonNode node) {
		if (!node.isNumber()) {
			return null;
		}
		BigDecimal value = new BigDecimal(node.asString());
		return value.signum() > 0 ? value : null;
	}
}
