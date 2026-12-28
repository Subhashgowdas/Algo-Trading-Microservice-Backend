package com.algotrade.marketdata.config;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Every setting of the service, {@code app.*}; each has a default here and a comment in
 * application.yaml.
 *
 * @param zone       the exchange's zone: trading days, candle times and expiries are in it
 * @param feedOrder  the brokers whose data a paper account (or a request that names no broker) is answered with: the
 *                   first of them the user is logged in to today
 * @param pricesFrom a broker whose own data is off, to the broker whose data its accounts are answered with instead (the
 *                   user logs in to that one too); none, or blank: they get no data
 */
@ConfigurationProperties("app")
public record MarketDataProperties(
		@DefaultValue("Asia/Kolkata") ZoneId zone,
		@DefaultValue({ "ZERODHA", "FYERS" }) List<String> feedOrder,
		@DefaultValue Map<String, String> pricesFrom,
		@DefaultValue Kite kite,
		@DefaultValue Fyers fyers,
		@DefaultValue Stream stream,
		@DefaultValue Instruments instruments,
		@DefaultValue Reference reference,
		@DefaultValue History history,
		@DefaultValue Options options,
		@DefaultValue Market market) {

	/**
	 * Kite Connect.
	 *
	 * @param enabled            off: every answer says Zerodha data is off (no sessions are read)
	 * @param apiUrl             the REST API
	 * @param wsUrl              the ticker WebSocket
	 * @param maxTokensPerSocket Kite takes at most 3000 instruments on one socket
	 * @param historicalPerSecond Kite's limit for historical candles, per API key
	 * @param quotesPerSecond    Kite's limit for the quote API, per API key
	 * @param silentFor          a socket that sent nothing (Kite beats every second) for this long is reopened
	 */
	public record Kite(
			@DefaultValue("false") boolean enabled,
			@DefaultValue("https://api.kite.trade") URI apiUrl,
			@DefaultValue("wss://ws.kite.trade") URI wsUrl,
			@DefaultValue("3s") Duration connectTimeout,
			@DefaultValue("10s") Duration readTimeout,
			@DefaultValue("3000") int maxTokensPerSocket,
			@DefaultValue("3") int historicalPerSecond,
			@DefaultValue("1") int quotesPerSecond,
			@DefaultValue("10s") Duration silentFor) {}

	/**
	 * How long an answer is shown before the broker is asked again, where a broker allows fewer requests than others.
	 *
	 * @param todayFor        today's candles, see {@link History}
	 * @param chainHistoryFor a chain's history, see {@link Options}
	 * @param optionScanFor   the scan of every underlying, see {@link Options}
	 * @param marketScanFor   the scan of an index's shares, see {@link Market}
	 */
	public record Pace(
			@DefaultValue("60s") Duration todayFor,
			@DefaultValue("15m") Duration chainHistoryFor,
			@DefaultValue("5m") Duration optionScanFor,
			@DefaultValue("30s") Duration marketScanFor) {}

	/** This broker's own settings where answers have to last longer. */
	public MarketDataProperties at(Pace pace) {
		return new MarketDataProperties(zone, feedOrder, pricesFrom, kite, fyers, stream, instruments, reference, history.at(pace),
				options.at(pace), market.at(pace));
	}

	/**
	 * Fyers API v3.
	 *
	 * @param enabled         off: every answer says Fyers data is off (no sessions are read)
	 * @param apiUrl          the account API (the profile says which plan the user has)
	 * @param dataUrl         candles, quotes and option chains
	 * @param symbolsUrl      the public instrument lists
	 * @param wsUrl           the live price socket
	 * @param depthUrl        the socket of order books 50 levels deep (tick-by-tick)
	 * @param depthLevels     how many of those levels are shown; 0: that socket is not used, depth is five levels
	 * @param lists           the lists to read, by file name
	 * @param indexNames      the file with each index's name on the price socket
	 * @param indexAliases    indices Fyers names otherwise than the exchange: Fyers symbol to the exchange's name
	 * @param source          how this application names itself on the price socket
	 * @param plan            STANDARD or PRIME; AUTO: as the user's profile says
	 * @param standard        what the Standard plan allows, kept a little under Fyers's own limits
	 * @param prime           what the Prime plan allows
	 * @param planFor         how long a plan read from the profile is good
	 * @param pauseFor        after Fyers refused a request for too many, nothing is sent for this long
	 * @param backgroundShare of the requests of a minute and a day, what reads nobody waits for may use
	 * @param heartbeatEvery  the price socket is told this often that we are here
	 * @param silentFor       a price socket that answers nothing for this long is reopened
	 * @param quotesFor       a price from the quote API is used again for this long
	 * @param overflowEvery   prices beyond what the socket takes are read this often, a request at a time
	 * @param interestFor     a chain's open interest is read again after this, when live prices come without it
	 */
	public record Fyers(
			@DefaultValue("false") boolean enabled,
			@DefaultValue("https://api-t1.fyers.in/api/v3") URI apiUrl,
			@DefaultValue("https://api-t1.fyers.in/data") URI dataUrl,
			@DefaultValue("https://public.fyers.in/sym_details") URI symbolsUrl,
			@DefaultValue("wss://socket.fyers.in/hsm/v1-5/prod") URI wsUrl,
			@DefaultValue("wss://rtsocket-api.fyers.in/versova") URI depthUrl,
			@DefaultValue("20") int depthLevels,
			@DefaultValue("3s") Duration connectTimeout,
			@DefaultValue("20s") Duration readTimeout,
			@DefaultValue({ "NSE_CM", "BSE_CM", "NSE_FO", "BSE_FO", "MCX_COM", "NSE_CD" }) List<String> lists,
			@DefaultValue("index_hsm_mapping.json") String indexNames,
			Map<String, String> indexAliases,
			@DefaultValue("market-data") String source,
			@DefaultValue("AUTO") PlanChoice plan,
			@DefaultValue Standard standard,
			@DefaultValue Prime prime,
			@DefaultValue("12h") Duration planFor,
			@DefaultValue("60s") Duration pauseFor,
			@DefaultValue("0.6") double backgroundShare,
			@DefaultValue("10s") Duration heartbeatEvery,
			@DefaultValue("30s") Duration silentFor,
			@DefaultValue("5s") Duration quotesFor,
			@DefaultValue("5s") Duration overflowEvery,
			@DefaultValue("60s") Duration interestFor,
			@DefaultValue Pace pace) {

		public enum PlanChoice {
			AUTO, STANDARD, PRIME
		}

		/** What a plan allows. A day of 0: as far back as there is data. */
		public interface Plan {
			int perSecond();

			int perMinute();

			int perDay();

			/** Instruments on the price socket. */
			int streamed();

			/** Instruments whose order book is read 50 levels deep. */
			int deepBooks();

			int intradayDays();

			int dailyDays();
		}

		public record Standard(
				@DefaultValue("4") int perSecond,
				@DefaultValue("45") int perMinute,
				@DefaultValue("4800") int perDay,
				@DefaultValue("100") int streamed,
				@DefaultValue("1") int deepBooks,
				@DefaultValue("360") int intradayDays,
				@DefaultValue("1800") int dailyDays) implements Plan {}

		public record Prime(
				@DefaultValue("8") int perSecond,
				@DefaultValue("450") int perMinute,
				@DefaultValue("480000") int perDay,
				@DefaultValue("5000") int streamed,
				@DefaultValue("5") int deepBooks,
				@DefaultValue("0") int intradayDays,
				@DefaultValue("0") int dailyDays) implements Plan {}

		public Fyers {
			indexAliases = indexAliases == null ? Map.of() : Map.copyOf(indexAliases);
			lists = List.copyOf(lists);
		}
	}

	/**
	 * Live ticks to the browser.
	 *
	 * @param pushEvery       a stream sends what changed at most this often (ticks are coalesced)
	 * @param chainPushEvery  an option-chain stream recalculates and sends the chain at most this often
	 * @param linger          an instrument nobody watches any more stays subscribed this long (a page
	 *                        reload does not unsubscribe and subscribe again)
	 * @param keepAliveEvery  an idle stream gets a comment this often, so proxies keep it open
	 * @param maxInstruments  per stream
	 * @param maxStreamsPerUser open streams per user
	 * @param timeout         a stream ends after this; the client opens a new one
	 */
	public record Stream(
			@DefaultValue("100ms") Duration pushEvery,
			@DefaultValue("1s") Duration chainPushEvery,
			@DefaultValue("30s") Duration linger,
			@DefaultValue("15s") Duration keepAliveEvery,
			@DefaultValue("300") int maxInstruments,
			@DefaultValue("10") int maxStreamsPerUser,
			@DefaultValue("30m") Duration timeout) {}

	/**
	 * A broker's instrument list, kept in memory.
	 *
	 * @param freshFrom  the brokers' new lists are out by then: the first read after it loads it again
	 * @param minRows    a smaller list is taken as broken and the previous one is kept
	 * @param retryAfter after a failed load, wait this long before trying again
	 */
	public record Instruments(
			@DefaultValue("08:30") LocalTime freshFrom,
			@DefaultValue("1000") int minRows,
			@DefaultValue("5m") Duration retryAfter) {}

	/**
	 * The exchange's public lists (NSE), for instrument search: which shares are ETFs, each company's sector, and
	 * the members of its indices.
	 *
	 * @param enabled      off: nothing is downloaded; ETFs are told by their name, and there are no sectors or lists
	 * @param baseUrl      where the files are; each path below is under it
	 * @param refreshEvery the lists change with the indices, twice a year: once a day is plenty
	 * @param retryAfter   after a failed load, wait this long before trying again
	 * @param timeout      to connect, and for each file
	 * @param etfs         the file of the ETFs
	 * @param sectors      the file with each company's industry
	 * @param groups       the ready-made lists
	 */
	public record Reference(
			@DefaultValue("false") boolean enabled,
			@DefaultValue("https://nsearchives.nseindia.com/content") String baseUrl,
			@DefaultValue("market-data/1.0") String userAgent,
			@DefaultValue("24h") Duration refreshEvery,
			@DefaultValue("30m") Duration retryAfter,
			@DefaultValue("10s") Duration timeout,
			String etfs,
			String sectors,
			List<GroupFile> groups) {

		/** One ready-made list: its code, the name shown, and its file. */
		public record GroupFile(String code, String name, String path) {}

		public Reference {
			groups = groups == null ? List.of() : List.copyOf(groups);
		}
	}

	/**
	 * The market as a whole.
	 *
	 * @param group           the ready-made list scanned when none is asked for (a code of {@link Reference#groups})
	 * @param scanFor         how long a scan is shown before it is read again
	 * @param averageDays     trading days a share's average volume is taken over
	 * @param participants    the file of a day's positions by participant, under {@link Reference#baseUrl}; {day} is the day
	 * @param participantsFor how long before a new day's file is looked for again
	 */
	public record Market(
			@DefaultValue("NIFTY_50") String group,
			@DefaultValue("15s") Duration scanFor,
			@DefaultValue("10") int averageDays,
			@DefaultValue("nsccl/fao_participant_oi_{day}.csv") String participants,
			@DefaultValue("30m") Duration participantsFor) {

		Market at(Pace pace) {
			return new Market(group, pace.marketScanFor(), averageDays, participants, participantsFor);
		}
	}

	/**
	 * Historical candles.
	 *
	 * @param todayFor        today's candles from the broker are reused this long (closed days are kept in the database)
	 * @param maxRequests     requests one read may need (a broker caps each request's range by interval)
	 * @param finalAfter      the broker's candle is taken as final this long after its end; live ticks no longer change it
	 * @param askAgainEvery   a weekday the broker had no candles for is asked again after this long
	 * @param askAgainFor     and for this long after the day; then it was a holiday
	 * @param sessionOpen     when each exchange's session opens: intraday candles count from it (NSE 09:15)
	 * @param sessionClose    when it closes: a price after it makes no candle
	 * @param specialSessions days with hours of their own on every exchange, such as Muhurat trading
	 */
	public record History(
			@DefaultValue("30s") Duration todayFor,
			@DefaultValue("20") int maxRequests,
			@DefaultValue("5s") Duration finalAfter,
			@DefaultValue("6h") Duration askAgainEvery,
			@DefaultValue("7d") Duration askAgainFor,
			Map<String, LocalTime> sessionOpen,
			Map<String, LocalTime> sessionClose,
			List<SpecialSession> specialSessions) {

		public record SpecialSession(LocalDate day, LocalTime open, LocalTime close) {}

		public History {
			sessionOpen = sessionOpen == null ? Map.of() : Map.copyOf(sessionOpen);
			sessionClose = sessionClose == null ? Map.of() : Map.copyOf(sessionClose);
			specialSessions = specialSessions == null ? List.of() : List.copyOf(specialSessions);
		}

		History at(Pace pace) {
			return new History(pace.todayFor(), maxRequests, finalAfter, askAgainEvery, askAgainFor, sessionOpen, sessionClose,
					specialSessions);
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
	 * @param stockExpiryClose the same for contracts on a stock, where it is another time (the closing auction)
	 * @param historyFor   how long a chain's history is shown before it is read again
	 * @param scanFor      how long a scan of every underlying is shown before it is read again
	 */
	public record Options(
			@DefaultValue("0.065") double riskFreeRate,
			@DefaultValue("15") int strikes,
			@DefaultValue("50") int maxStrikes,
			Map<String, String> spots,
			Map<String, LocalTime> expiryClose,
			Map<String, LocalTime> stockExpiryClose,
			@DefaultValue("3m") Duration historyFor,
			@DefaultValue("1m") Duration scanFor) {

		private static final LocalTime NSE_CLOSE = LocalTime.of(15, 30);

		public Options {
			spots = spots == null ? Map.of() : Map.copyOf(spots);
			expiryClose = expiryClose == null ? Map.of() : Map.copyOf(expiryClose);
			stockExpiryClose = stockExpiryClose == null ? Map.of() : Map.copyOf(stockExpiryClose);
		}

		/** When a contract on {@code underlying} of {@code exchange} stops trading on its expiry day. */
		public Instant expiresAt(String exchange, String underlying, LocalDate expiry, ZoneId zone) {
			LocalTime close = expiryClose.getOrDefault(exchange, NSE_CLOSE);
			return expiry.atTime(spots.containsKey(underlying) ? close : stockExpiryClose.getOrDefault(exchange, close))
					.atZone(zone).toInstant();
		}

		Options at(Pace pace) {
			return new Options(riskFreeRate, strikes, maxStrikes, spots, expiryClose, stockExpiryClose, pace.chainHistoryFor(),
					pace.optionScanFor());
		}
	}
}
