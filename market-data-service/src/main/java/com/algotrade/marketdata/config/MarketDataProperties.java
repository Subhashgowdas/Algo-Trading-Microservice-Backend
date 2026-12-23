package com.algotrade.marketdata.config;

import java.net.URI;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Every setting of the service, {@code app.*}; each has a default here and a comment in
 * application.yaml.
 *
 * @param zone the exchange's zone: trading days, candle times and expiries are in it
 */
@ConfigurationProperties("app")
public record MarketDataProperties(
		@DefaultValue("Asia/Kolkata") ZoneId zone,
		@DefaultValue Kite kite,
		@DefaultValue Stream stream,
		@DefaultValue Instruments instruments,
		@DefaultValue History history,
		@DefaultValue Options options) {

	/**
	 * Kite Connect.
	 *
	 * @param enabled            off: every answer says Zerodha data is off (no sessions are read)
	 * @param apiUrl             the REST API
	 * @param wsUrl              the ticker WebSocket
	 * @param maxTokensPerSocket Kite takes at most 3000 instruments on one socket
	 * @param historicalPerSecond Kite's limit for historical candles, per API key
	 * @param quotesPerSecond    Kite's limit for the quote API, per API key
	 */
	public record Kite(
			@DefaultValue("false") boolean enabled,
			@DefaultValue("https://api.kite.trade") URI apiUrl,
			@DefaultValue("wss://ws.kite.trade") URI wsUrl,
			@DefaultValue("3s") Duration connectTimeout,
			@DefaultValue("10s") Duration readTimeout,
			@DefaultValue("3000") int maxTokensPerSocket,
			@DefaultValue("3") int historicalPerSecond,
			@DefaultValue("1") int quotesPerSecond) {}

	/**
	 * Live ticks to the browser.
	 *
	 * @param pushEvery       a stream sends what changed at most this often (ticks are coalesced)
	 * @param chainPushEvery  an option-chain stream recalculates and sends the chain at most this often
	 * @param linger          an instrument nobody watches any more stays subscribed this long (a page
	 *                        reload does not unsubscribe and subscribe again)
	 * @param silentFor       a socket that sent nothing (not even a heartbeat) for this long is reopened
	 * @param keepAliveEvery  an idle stream gets a comment this often, so proxies keep it open
	 * @param maxInstruments  per stream
	 * @param maxStreamsPerUser open streams per user
	 * @param timeout         a stream ends after this; the client opens a new one
	 */
	public record Stream(
			@DefaultValue("250ms") Duration pushEvery,
			@DefaultValue("1s") Duration chainPushEvery,
			@DefaultValue("30s") Duration linger,
			@DefaultValue("10s") Duration silentFor,
			@DefaultValue("15s") Duration keepAliveEvery,
			@DefaultValue("200") int maxInstruments,
			@DefaultValue("5") int maxStreamsPerUser,
			@DefaultValue("30m") Duration timeout) {}

	/**
	 * Kite's instrument list, kept in memory.
	 *
	 * @param freshFrom  Kite's new list is out by then: the first read after it loads it again
	 * @param minRows    a smaller list is taken as broken and the previous one is kept
	 * @param retryAfter after a failed load, wait this long before trying again
	 */
	public record Instruments(
			@DefaultValue("08:30") LocalTime freshFrom,
			@DefaultValue("1000") int minRows,
			@DefaultValue("5m") Duration retryAfter) {}

	/**
	 * Historical candles.
	 *
	 * @param todayFor    today's candles from Kite are reused this long (closed days are kept in the database)
	 * @param maxRequests Kite requests one read may need (Kite caps each request's range by interval)
	 * @param sessionOpen when each exchange's session opens: intraday candles count from it (NSE 09:15)
	 */
	public record History(
			@DefaultValue("30s") Duration todayFor,
			@DefaultValue("20") int maxRequests,
			Map<String, LocalTime> sessionOpen) {

		public History {
			sessionOpen = sessionOpen == null ? Map.of() : Map.copyOf(sessionOpen);
		}
	}

	/**
	 * The option chain.
	 *
	 * @param riskFreeRate yearly, as a fraction (0.065 = 6.5 %), for IV and Greeks
	 * @param strikes      strikes each side of the at-the-money one, unless the request asks otherwise
	 * @param maxStrikes   the most a request may ask for, each side
	 * @param spots        the index an underlying's options are priced on, e.g. NIFTY: NSE:NIFTY 50;
	 *                     a stock's spot is NSE:{name}; commodities and currencies: their nearest future
	 * @param expiryClose  when contracts on each exchange stop trading on their expiry day
	 */
	public record Options(
			@DefaultValue("0.065") double riskFreeRate,
			@DefaultValue("15") int strikes,
			@DefaultValue("50") int maxStrikes,
			Map<String, String> spots,
			Map<String, LocalTime> expiryClose) {

		public Options {
			spots = spots == null ? Map.of() : Map.copyOf(spots);
			expiryClose = expiryClose == null ? Map.of() : Map.copyOf(expiryClose);
		}
	}
}
