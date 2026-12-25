package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.charges.ChargeRate.Component;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;

/**
 * The admin's rate table. Rates are only ever added: a change is a new row from its date (now, or
 * later), never back-dated, so a fill already priced keeps its charges and a new one takes the rate
 * of its own time.
 */
@Service
public class ChargeRatesService {

	/** A new rate may start this far ahead at most. */
	static final Duration MAX_AHEAD = Duration.ofDays(366);
	/** A start this little in the past counts as now (clocks differ). */
	static final Duration SLACK = Duration.ofMinutes(5);

	/**
	 * One rate, and whether it is the one in force now for its segment, exchange, charge and side.
	 */
	public record RateView(long id, String brokerCode, Segment segment, String exchange, Component component,
			ChargeRate.Side side, BigDecimal percent, BigDecimal flat, BigDecimal cap, boolean taxable,
			Instant effectiveFrom, boolean inForce, long changedBy, String note, Instant createdAt) {}

	public record RateRequest(String brokerCode, Segment segment, String exchange, Component component,
			ChargeRate.Side side, BigDecimal percent, BigDecimal flat, BigDecimal cap, Boolean taxable,
			Instant effectiveFrom, String note) {}

	private final ChargeRateRepository rates;
	private final ChargeRateBook book;
	private final Clock clock;

	public ChargeRatesService(ChargeRateRepository rates, ChargeRateBook book, Clock clock) {
		this.rates = rates;
		this.book = book;
		this.clock = clock;
	}

	/** The broker's rates, newest first, each marked in force now or not (superseded, or not yet started). */
	@Transactional(readOnly = true)
	public List<RateView> list(String brokerCode) {
		String broker = broker(brokerCode);
		Instant now = clock.instant();
		List<ChargeRate> all = rates.findByBrokerCodeOrderByEffectiveFromDescIdDesc(broker);
		return all.stream().map(r -> view(r, inForce(r, all, now))).toList();
	}

	@Transactional
	public RateView add(long adminId, RateRequest body) {
		String broker = broker(body.brokerCode());
		if (body.segment() == null || body.component() == null || body.side() == null) {
			throw new TradingException(TradingError.RATE_INVALID, "A rate needs segment, component and side.");
		}
		String exchange = body.exchange() == null || body.exchange().isBlank() ? ChargeRate.ANY_EXCHANGE
				: body.exchange().trim().toUpperCase(Locale.ROOT);
		if (!ChargeRate.ANY_EXCHANGE.equals(exchange) && !exchange.matches("[A-Z]{2,6}")) {
			throw new TradingException(TradingError.RATE_INVALID, "An exchange is 2-6 letters (NSE), or * for every exchange.");
		}
		BigDecimal percent = body.percent() == null ? BigDecimal.ZERO : body.percent();
		BigDecimal flat = body.flat() == null ? BigDecimal.ZERO : body.flat();
		if (percent.signum() < 0 || percent.compareTo(BigDecimal.valueOf(100)) > 0 || percent.scale() > 8) {
			throw new TradingException(TradingError.RATE_INVALID, "percent is 0 to 100, at most 8 decimals.");
		}
		if (flat.signum() < 0 || flat.scale() > 2 || (body.cap() != null && (body.cap().signum() < 0 || body.cap().scale() > 2))) {
			throw new TradingException(TradingError.RATE_INVALID, "flat and cap are rupees, 0 or more, at most 2 decimals.");
		}
		Instant now = clock.instant();
		Instant from = body.effectiveFrom() == null ? now : body.effectiveFrom();
		if (from.isBefore(now.minus(SLACK))) {
			throw new TradingException(TradingError.RATE_BACKDATED, "A rate starts now or later: fills already priced keep"
					+ " the charges they had.");
		}
		if (from.isAfter(now.plus(MAX_AHEAD))) {
			throw new TradingException(TradingError.RATE_INVALID, "A rate starts within a year.");
		}
		boolean taxable = body.taxable() != null ? body.taxable() : switch (body.component()) {
			case BROKERAGE, EXCHANGE, SEBI, IPFT -> true;
			default -> false;
		};
		String note = body.note() == null ? null : body.note().trim();
		if (note != null && note.length() > 300) {
			throw new TradingException(TradingError.RATE_INVALID, "A note is at most 300 characters.");
		}
		ChargeRate saved = rates.save(ChargeRate.of(broker, body.segment(), exchange, body.component(), body.side(),
				percent, flat, body.cap(), taxable, from.isBefore(now) ? now : from, adminId, note, now));
		book.changed();
		List<ChargeRate> all = rates.findByBrokerCodeOrderByEffectiveFromDescIdDesc(broker);
		return view(saved, inForce(saved, all, now));
	}

	/** In force now: started, and no later-started row for the same segment, exchange, charge and side. */
	static boolean inForce(ChargeRate r, List<ChargeRate> all, Instant now) {
		if (r.getEffectiveFrom().isAfter(now)) {
			return false;
		}
		return all.stream().noneMatch(o -> o != r && same(o, r) && !o.getEffectiveFrom().isAfter(now)
				&& (o.getEffectiveFrom().isAfter(r.getEffectiveFrom())
						|| (o.getEffectiveFrom().equals(r.getEffectiveFrom()) && o.getId() != null && r.getId() != null
								&& o.getId() > r.getId())));
	}

	private static boolean same(ChargeRate a, ChargeRate b) {
		return a.getSegment() == b.getSegment() && a.getComponent() == b.getComponent() && a.getSide() == b.getSide()
				&& Objects.equals(a.getExchange(), b.getExchange()) && a.getBrokerCode().equals(b.getBrokerCode());
	}

	private static String broker(String brokerCode) {
		String code = brokerCode == null ? "" : brokerCode.trim().toUpperCase(Locale.ROOT);
		if (!BrokerProfile.isCode(code) || TradingMode.of(code) == TradingMode.PAPER) {
			throw new TradingException(TradingError.RATE_INVALID, "Rates are a live broker's; paper uses its feed"
					+ " broker's.");
		}
		return code;
	}

	private static RateView view(ChargeRate r, boolean inForce) {
		return new RateView(r.getId() == null ? 0 : r.getId(), r.getBrokerCode(), r.getSegment(), r.getExchange(),
				r.getComponent(), r.getSide(), r.getPercent(), r.getFlat(), r.getCap(), r.isTaxable(), r.getEffectiveFrom(),
				inForce, r.getChangedBy(), r.getNote(), r.getCreatedAt());
	}
}
