package com.algotrade.orderservice.trading;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperExchange;

/**
 * Which brokers a request may name: those of the side bound to it (paper or live). The mode safety
 * check lives here, so a paper screen can never reach a live broker, nor a live screen paper.
 */
@Component
public class BrokerSides {

	public static final String PAPER = PaperExchange.CODE;

	private final BrokerRegistry brokers;

	public BrokerSides(BrokerRegistry brokers) {
		this.brokers = brokers;
	}

	/**
	 * Where plans can go on the bound side: PAPER on paper, each live broker that is switched on in
	 * live. With no side bound, both (PAPER first).
	 */
	public List<String> codes() {
		TradingMode mode = ModeContext.current().orElse(null);
		Stream<String> paperSide = mode == TradingMode.LIVE ? Stream.empty() : Stream.of(PAPER);
		Stream<String> liveSide = mode == TradingMode.PAPER ? Stream.empty() : brokers.live().stream();
		return Stream.concat(paperSide, liveSide).toList();
	}

	/**
	 * The broker a request names, upper-cased and checked against the bound side; none named: the
	 * side's own (PAPER on paper, the first live broker in live).
	 */
	public String brokerFor(String asked) {
		if (asked == null || asked.isBlank()) {
			TradingMode mode = ModeContext.current().orElse(TradingMode.PAPER);
			if (mode == TradingMode.PAPER) {
				return PAPER;
			}
			return brokers.live().stream().findFirst().orElseThrow(
					() -> new TradingException(TradingError.BROKER_NOT_AVAILABLE, "No live broker is switched on here."));
		}
		String code = asked.trim().toUpperCase(Locale.ROOT);
		requireSide(code);
		return code;
	}

	/** Whose instrument list an account uses ({@link BrokerRegistry#listCode}). Checked like {@link #brokerFor}. */
	public String listBroker(String asked) {
		return brokers.listCode(brokerFor(asked));
	}

	/** The broker whose charge rates the trader's account pays ({@link BrokerRegistry#marketCode}). */
	public String ratesBroker(String asked, long userId) {
		return brokers.marketCode(brokerFor(asked), userId);
	}

	/** The broker switched on here under {@code brokerCode}, or 409 BROKER_NOT_AVAILABLE. */
	public Broker broker(String brokerCode) {
		String code = brokerCode == null ? "" : brokerCode.trim().toUpperCase(Locale.ROOT);
		return brokers.find(code).orElseThrow(
				() -> new TradingException(TradingError.BROKER_NOT_AVAILABLE, code + " is not switched on here."));
	}

	/** The broker switched on here under {@code brokerCode} (exactly as stored on a plan), if any. */
	public Optional<Broker> find(String brokerCode) {
		return brokers.find(brokerCode);
	}

	/** The live brokers switched on here (ZERODHA). */
	public List<String> live() {
		return brokers.live();
	}

	/**
	 * The mode safety check: a broker of the other side is refused (409 MODE_MISMATCH), so a paper
	 * screen can never place, read or change anything live, nor a live one anything on paper.
	 */
	public static void requireSide(String brokerCode) {
		TradingMode bound = ModeContext.current().orElse(null);
		if (bound == null || brokerCode == null || brokerCode.isBlank()) {
			return; // no side bound, or no broker named (refused on its own as BROKER_NOT_AVAILABLE)
		}
		if (bound != TradingMode.of(brokerCode)) {
			throw new TradingException(TradingError.MODE_MISMATCH, bound == TradingMode.PAPER
					? brokerCode.trim().toUpperCase(Locale.ROOT) + " is live trading, but you are working on paper. Switch to live first."
					: "PAPER is paper trading, but you are working on live. Switch to paper first.");
		}
	}
}
