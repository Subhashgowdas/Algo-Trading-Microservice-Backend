package com.algotrade.marketdata.fyers;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpHeaders;
import org.springframework.web.util.UriBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.algotrade.marketdata.broker.BrokerHttp;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.broker.MarketDataException.Reason;
import com.algotrade.marketdata.broker.RequestBudget;
import com.algotrade.marketdata.broker.RequestBudget.Limits;
import com.algotrade.marketdata.config.MarketDataProperties.Fyers;
import com.algotrade.security.brokersession.BrokerSession;

/**
 * Fyers API v3 REST, read-only. Fyers answers {@code {"s":"ok","code":200,...}} or
 * {@code {"s":"error","code":-300,"message":...}}, often with HTTP 200, so only {@code s} says whether it worked.
 * Every data request goes through the {@link RequestBudget} of the user's plan: over the limit a few times, Fyers
 * blocks the app until the next day.
 */
class FyersHttp {

	private static final String AUTHORIZATION = "{apiKey}:{accessToken}";
	/** A page waits at most this long for its turn. */
	private static final Duration MAX_WAIT = Duration.ofSeconds(15);
	private static final int TOO_MANY = 429;
	/** Token expired, invalid, or refused; 401 in newer answers. */
	private static final Set<Integer> LOGIN_CODES = Set.of(-8, -15, -16, -17, 401);
	private static final Set<Integer> LIMIT_CODES = Set.of(-429, -360, TOO_MANY);
	private static final Set<Integer> INPUT_CODES = Set.of(-50, -300, -310);

	private final BrokerHttp api;
	private final BrokerHttp data;
	private final BrokerHttp symbols;
	private final RequestBudget budget;
	private final FyersPlans plans;
	private final Duration pauseFor;
	private final JsonMapper json = JsonMapper.builder().build();

	FyersHttp(Fyers settings, Clock clock) {
		this.api = new BrokerHttp(FyersFeed.BROKER.name(), settings.apiUrl(), settings.connectTimeout(), settings.readTimeout());
		this.data = new BrokerHttp(FyersFeed.BROKER.name(), settings.dataUrl(), settings.connectTimeout(), settings.readTimeout());
		this.symbols = new BrokerHttp(FyersFeed.BROKER.name(), settings.symbolsUrl(), settings.connectTimeout(), settings.readTimeout());
		this.budget = new RequestBudget(FyersFeed.BROKER.name(), MAX_WAIT, settings.backgroundShare(), clock);
		this.plans = new FyersPlans(settings, this::isPrime, clock);
		this.pauseFor = settings.pauseFor();
	}

	Fyers.Plan plan(BrokerSession session) {
		return plans.of(session);
	}

	/** {@code GET /data/{path}}: the whole answer, once Fyers says it is one. */
	JsonNode data(BrokerSession session, String path, Map<String, ?> query) {
		Fyers.Plan plan = plans.of(session);
		budget.acquire(session.apiKey(), new Limits(plan.perSecond(), plan.perMinute(), plan.perDay()));
		return answer(session, data.get(b -> {
			UriBuilder uri = b.path("/" + path);
			query.keySet().forEach(name -> uri.queryParam(name, "{" + name + "}"));
			return uri.build(query);
		}, headers(session)));
	}

	/** A public file of the symbol lists. */
	void file(String name, BrokerHttp.BodyReader reader) {
		BrokerHttp.Answer refused = symbols.download(b -> b.path("/{name}").build(name), Map.of(), "list " + name, reader);
		if (refused != null) {
			throw new MarketDataException(Reason.UNAVAILABLE, "Fyers's list " + name + " answered HTTP " + refused.status() + ".");
		}
	}

	private boolean isPrime(BrokerSession session) {
		return answer(session, api.get(b -> b.path("/profile").build(), headers(session))).path("data").path("is_prime").asBoolean(false);
	}

	private static Map<String, String> headers(BrokerSession session) {
		return Map.of(HttpHeaders.AUTHORIZATION, session.authorization(AUTHORIZATION));
	}

	private JsonNode answer(BrokerSession session, BrokerHttp.Answer answer) {
		JsonNode root;
		try {
			root = json.readTree(answer.body());
		} catch (JacksonException e) {
			root = json.missingNode();
		}
		String state = root.path("s").asString("");
		if (answer.ok() && ("ok".equals(state) || "no_data".equals(state))) {
			return root;
		}
		int code = root.path("code").asInt(0);
		String message = BrokerHttp.shorten(root.path("message").asString("HTTP " + answer.status()));
		if (answer.status() == TOO_MANY || LIMIT_CODES.contains(code)) {
			budget.pause(session.apiKey(), pauseFor);
			throw new MarketDataException(Reason.RATE_LIMITED, "Fyers says too many requests; it is asked again in "
					+ pauseFor.toSeconds() + " seconds.");
		}
		if (answer.status() == 401 || LOGIN_CODES.contains(code)) {
			throw new MarketDataException(Reason.NOT_LOGGED_IN,
					"The Fyers login has expired or has no data permission: log in to Fyers again (" + message + ").");
		}
		if (answer.status() == 403) {
			throw new MarketDataException(Reason.UNAVAILABLE,
					"Fyers does not allow this app to read market data. Check the app's permissions at Fyers (" + message + ").");
		}
		if (INPUT_CODES.contains(code) || answer.status() == 400 || answer.status() == 422) {
			throw MarketDataException.invalid("Fyers refused the request: " + message);
		}
		throw new MarketDataException(Reason.UNAVAILABLE, "Fyers did not give the data: " + message);
	}
}
