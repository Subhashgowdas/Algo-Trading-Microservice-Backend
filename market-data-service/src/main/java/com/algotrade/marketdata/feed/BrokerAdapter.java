package com.algotrade.marketdata.feed;

import java.time.Duration;
import java.util.function.Function;

import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.port.CandleHistory;
import com.algotrade.marketdata.port.CandleSource;
import com.algotrade.marketdata.port.DeepDepth;
import com.algotrade.marketdata.port.InstrumentSource;
import com.algotrade.marketdata.port.OpenInterest;
import com.algotrade.marketdata.port.QuoteSource;
import com.algotrade.marketdata.port.TickerProtocol;
import com.algotrade.marketdata.ticks.Mode;

/**
 * What a broker brings to its feed; everything else is the same for all of them. A new broker is a package with
 * these parts and one line in MarketDataConfig.
 *
 * @param openInterest what its live prices do not carry, for the brokers that need it from their candles
 * @param deepDepth    order books deeper than five levels; null for a broker without
 * @param legMode      the lightest mode with a contract's best bid and ask
 * @param quotesFor    how long a price of its quote API is used again
 * @param overflowEvery how often prices beyond its socket are read
 * @param settings     the service's settings, with this broker's pace
 */
public record BrokerAdapter(BrokerAccess access, InstrumentSource instruments, CandleSource candles, QuoteSource quotes,
		TickerProtocol ticker, Function<CandleHistory, OpenInterest> openInterest, DeepDepth deepDepth, Mode legMode, Duration quotesFor,
		Duration overflowEvery, MarketDataProperties settings) {}
