package com.algotrade.orderservice.contracts;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.cache.EffectiveIndex;
import com.algotrade.orderservice.cache.Snapshot;
import com.algotrade.orderservice.charges.Segment;
import com.algotrade.orderservice.discipline.Contract;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;
import com.algotrade.orderservice.instruments.InstrumentService;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;

/**
 * Contract multipliers and freeze limits: what one quantity of a contract is worth, and the most one order
 * may hold. An admin keeps both, effective-dated like charge rates; a multiplier nobody keeps is taken from the
 * broker's instrument list, where the broker publishes it (Fyers does, Kite shows it only on a position). A plan
 * reads them through {@link #contract}: paper with those of the broker the trader is logged in to, so a paper
 * trade is sized and valued as the same trade would be live. The size of a contract is the exchange's, so paper,
 * which goes by several brokers, takes it from any of them that says it; a live account only from its own.
 * <p>
 * The underlying is the {@code name} column of the broker's instrument list (CRUDEOIL for CRUDEOIL26JANFUT).
 * <p>
 * Both are held in memory ({@link EffectiveIndex}), so a plan check reads no database: loaded again after an
 * admin's change here, or within {@link #MAX_AGE} of one made by hand.
 */
@Service
public class ContractSpecs {

	static final Duration MAX_AHEAD = Duration.ofDays(366);
	static final Duration SLACK = Duration.ofMinutes(5);
	static final Duration MAX_AGE = Duration.ofMinutes(5);

	/** A multiplier or freeze limit and the rows that replace it. */
	private record Key(String brokerCode, String exchange, String underlying) {}

	private record Specs(EffectiveIndex<Key, ContractMultiplier> multipliers, EffectiveIndex<Key, FreezeLimit> freezeLimits) {}

	public record MultiplierView(long id, String brokerCode, String exchange, String underlying, BigDecimal multiplier,
			Instant effectiveFrom, boolean inForce, long changedBy, String note, Instant createdAt) {}

	public record FreezeLimitView(long id, String brokerCode, String exchange, String underlying, int maxQuantity,
			Instant effectiveFrom, boolean inForce, long changedBy, String note, Instant createdAt) {}

	public record ContractsView(List<MultiplierView> multipliers, List<FreezeLimitView> freezeLimits) {}

	public record MultiplierRequest(String brokerCode, String exchange, String underlying, BigDecimal multiplier,
			Instant effectiveFrom, String note) {}

	public record FreezeLimitRequest(String brokerCode, String exchange, String underlying, Integer maxQuantity,
			Instant effectiveFrom, String note) {}

	private final ContractMultiplierRepository multipliers;
	private final FreezeLimitRepository freezeLimits;
	private final InstrumentService instruments;
	private final BrokerRegistry brokers;
	private final Clock clock;
	private final Snapshot<Specs> specs;

	public ContractSpecs(ContractMultiplierRepository multipliers, FreezeLimitRepository freezeLimits,
			InstrumentService instruments, BrokerRegistry brokers, Clock clock) {
		this.multipliers = multipliers;
		this.freezeLimits = freezeLimits;
		this.instruments = instruments;
		this.brokers = brokers;
		this.clock = clock;
		this.specs = new Snapshot<>(() -> new Specs(
				EffectiveIndex.of(multipliers.findAll(), m -> new Key(m.getBrokerCode(), m.getExchange(), m.getUnderlying()),
						ContractMultiplier::getEffectiveFrom, Comparator.comparing(ContractMultiplier::getId,
								Comparator.nullsFirst(Comparator.naturalOrder()))),
				EffectiveIndex.of(freezeLimits.findAll(), f -> new Key(f.getBrokerCode(), f.getExchange(), f.getUnderlying()),
						FreezeLimit::getEffectiveFrom, Comparator.comparing(FreezeLimit::getId,
								Comparator.nullsFirst(Comparator.naturalOrder())))),
				MAX_AGE, clock);
	}

	/**
	 * What {@code instrument} (EXCHANGE:SYMBOL) is at {@code brokerCode} for {@code userId} now (PAPER: at the broker
	 * the trader is logged in to). An MCX, CDS or BCD contract whose multiplier is not known comes back with a
	 * {@code problem}, never a guess.
	 */
	public Contract contract(long userId, String brokerCode, String instrument) {
		String broker = brokerCode == null ? "" : brokerCode.trim().toUpperCase(Locale.ROOT);
		List<String> markets = brokers.marketCodes(broker, userId);
		String text = instrument == null ? "" : instrument.trim().toUpperCase(Locale.ROOT);
		int colon = text.indexOf(':');
		String exchange = Segment.exchangeOf(text);
		boolean multiplied = Exchange.find(exchange).map(Exchange::quantityInContracts).orElse(false);
		if (markets.isEmpty() || colon < 1) {
			return multiplied ? problem("Paper has no price feed broker (app.paper.price-feed), so the contract size of "
					+ text + " is unknown.") : Contract.PLAIN;
		}
		Optional<InstrumentView> listed = instruments.find(brokers.listCode(broker), exchange, text.substring(colon + 1));
		String underlying = listed.map(InstrumentView::name).map(n -> n.trim().toUpperCase(Locale.ROOT))
				.filter(n -> !n.isEmpty()).orElse(null);
		Instant now = clock.instant();
		Specs held = specs.get();
		BigDecimal multiplier = BigDecimal.ONE;
		if (multiplied) {
			if (underlying == null) {
				return problem(text + " is not on " + BrokerProfile.name(markets.getFirst()) + "'s instrument list here, so"
						+ " its contract size is unknown. Load the list and try again.");
			}
			Optional<BigDecimal> known = markets.stream().limit(1).flatMap(code -> kept(held, code, exchange, underlying, now))
					.findFirst()
					.or(() -> listed.map(InstrumentView::contractSize).filter(size -> size.signum() > 0))
					.or(() -> markets.stream().skip(1).flatMap(code -> kept(held, code, exchange, underlying, now)).findFirst());
			if (known.isEmpty()) {
				return problem(BrokerProfile.name(markets.getFirst()) + " does not say how many units one " + underlying
						+ " contract on " + exchange + " is, so its risk and value cannot be worked out. An admin adds it"
						+ " under Contracts.");
			}
			multiplier = known.get();
		}
		// the underlying's own limit wins over the exchange's limit for every contract (*)
		Optional<FreezeLimit> freeze = underlying == null ? Optional.empty()
				: held.freezeLimits().at(new Key(markets.getFirst(), exchange, underlying), now);
		if (freeze.isEmpty()) {
			freeze = held.freezeLimits().at(new Key(markets.getFirst(), exchange, FreezeLimit.ANY), now);
		}
		return new Contract(multiplier, freeze.map(FreezeLimit::getMaxQuantity).orElse(null),
				freeze.map(f -> (FreezeLimit.ANY.equals(f.getUnderlying()) ? "every contract" : f.getUnderlying())
						+ " on " + exchange).orElse(null),
				null);
	}

	/** The multiplier an admin keeps for the underlying at {@code broker}, if any. */
	private static Stream<BigDecimal> kept(Specs held, String broker, String exchange, String underlying, Instant now) {
		return held.multipliers().at(new Key(broker, exchange, underlying), now).map(ContractMultiplier::getMultiplier).stream();
	}

	private static Contract problem(String why) {
		return new Contract(null, null, null, why);
	}

	// ---------------------------------------------------------------- admin

	@Transactional(readOnly = true)
	public ContractsView list(String brokerCode) {
		String broker = broker(brokerCode);
		Instant now = clock.instant();
		List<ContractMultiplier> ms = multipliers.findByBrokerCodeOrderByEffectiveFromDescIdDesc(broker);
		List<FreezeLimit> fs = freezeLimits.findByBrokerCodeOrderByEffectiveFromDescIdDesc(broker);
		return new ContractsView(
				ms.stream().map(m -> view(m, inForce(m.getId(), m.getEffectiveFrom(), m.getExchange(), m.getUnderlying(),
						ms.stream().map(o -> new Row(o.getId(), o.getEffectiveFrom(), o.getExchange(), o.getUnderlying()))
								.toList(), now))).toList(),
				fs.stream().map(f -> view(f, inForce(f.getId(), f.getEffectiveFrom(), f.getExchange(), f.getUnderlying(),
						fs.stream().map(o -> new Row(o.getId(), o.getEffectiveFrom(), o.getExchange(), o.getUnderlying()))
								.toList(), now))).toList());
	}

	@Transactional
	public MultiplierView addMultiplier(long adminId, MultiplierRequest body) {
		String broker = broker(body.brokerCode());
		String exchange = exchange(body.exchange());
		if (!Exchange.find(exchange).map(Exchange::quantityInContracts).orElse(false)) {
			throw new TradingException(TradingError.CONTRACT_INVALID, "Multipliers are kept for MCX, CDS and BCD; "
					+ exchange + " counts quantity in units.");
		}
		BigDecimal value = body.multiplier();
		if (value == null || value.signum() <= 0 || value.scale() > 4 || value.compareTo(BigDecimal.valueOf(10_000_000)) > 0) {
			throw new TradingException(TradingError.CONTRACT_INVALID, "multiplier is above 0, at most 4 decimals.");
		}
		Instant now = clock.instant();
		Instant from = from(body.effectiveFrom(), now);
		ContractMultiplier saved = multipliers.save(ContractMultiplier.of(broker, exchange, underlying(body.underlying(), false),
				value, from, adminId, note(body.note()), now));
		specs.changed();
		return list(broker).multipliers().stream().filter(v -> v.id() == saved.getId()).findFirst()
				.orElseGet(() -> view(saved, false));
	}

	@Transactional
	public FreezeLimitView addFreezeLimit(long adminId, FreezeLimitRequest body) {
		String broker = broker(body.brokerCode());
		String exchange = exchange(body.exchange());
		if (body.maxQuantity() == null || body.maxQuantity() < 1) {
			throw new TradingException(TradingError.CONTRACT_INVALID, "maxQuantity is at least 1.");
		}
		Instant now = clock.instant();
		Instant from = from(body.effectiveFrom(), now);
		FreezeLimit saved = freezeLimits.save(FreezeLimit.of(broker, exchange, underlying(body.underlying(), true),
				body.maxQuantity(), from, adminId, note(body.note()), now));
		specs.changed();
		return list(broker).freezeLimits().stream().filter(v -> v.id() == saved.getId()).findFirst()
				.orElseGet(() -> view(saved, false));
	}

	private record Row(Long id, Instant from, String exchange, String underlying) {}

	/** In force now: started, and no later-started row for the same exchange and underlying. */
	private static boolean inForce(Long id, Instant from, String exchange, String underlying, List<Row> all, Instant now) {
		if (from.isAfter(now)) {
			return false;
		}
		return all.stream().noneMatch(o -> !o.id().equals(id) && o.exchange().equals(exchange)
				&& o.underlying().equals(underlying) && !o.from().isAfter(now)
				&& (o.from().isAfter(from) || (o.from().equals(from) && o.id() > id)));
	}

	private static Instant from(Instant asked, Instant now) {
		Instant from = asked == null ? now : asked;
		if (from.isBefore(now.minus(SLACK))) {
			throw new TradingException(TradingError.CONTRACT_BACKDATED, "A change starts now or later: plans already decided"
					+ " keep what they were decided with.");
		}
		if (from.isAfter(now.plus(MAX_AHEAD))) {
			throw new TradingException(TradingError.CONTRACT_INVALID, "A change starts within a year.");
		}
		return from.isBefore(now) ? now : from;
	}

	private static String broker(String brokerCode) {
		String code = brokerCode == null ? "" : brokerCode.trim().toUpperCase(Locale.ROOT);
		if (!BrokerProfile.isCode(code) || TradingMode.of(code) == TradingMode.PAPER) {
			throw new TradingException(TradingError.CONTRACT_INVALID, "Contracts are a live broker's; paper uses its feed"
					+ " broker's.");
		}
		return code;
	}

	private static String exchange(String exchange) {
		String code = exchange == null ? "" : exchange.trim().toUpperCase(Locale.ROOT);
		if (!code.matches("[A-Z]{2,6}")) {
			throw new TradingException(TradingError.CONTRACT_INVALID, "An exchange is 2-6 letters (MCX).");
		}
		return code;
	}

	private static String underlying(String underlying, boolean anyAllowed) {
		String name = underlying == null ? "" : underlying.trim().toUpperCase(Locale.ROOT);
		if (anyAllowed && FreezeLimit.ANY.equals(name)) {
			return name;
		}
		if (name.isEmpty() || name.length() > 40 || name.contains(":") || name.contains("*")) {
			throw new TradingException(TradingError.CONTRACT_INVALID, "The underlying is the instrument list's name"
					+ " (CRUDEOIL, NIFTY), at most 40 characters" + (anyAllowed ? ", or * for every one." : "."));
		}
		return name;
	}

	private static String note(String note) {
		String text = note == null ? null : note.trim();
		if (text != null && text.length() > 300) {
			throw new TradingException(TradingError.CONTRACT_INVALID, "A note is at most 300 characters.");
		}
		return text == null || text.isEmpty() ? null : text;
	}

	private static MultiplierView view(ContractMultiplier m, boolean inForce) {
		return new MultiplierView(m.getId() == null ? 0 : m.getId(), m.getBrokerCode(), m.getExchange(), m.getUnderlying(),
				m.getMultiplier(), m.getEffectiveFrom(), inForce, m.getChangedBy(), m.getNote(), m.getCreatedAt());
	}

	private static FreezeLimitView view(FreezeLimit f, boolean inForce) {
		return new FreezeLimitView(f.getId() == null ? 0 : f.getId(), f.getBrokerCode(), f.getExchange(), f.getUnderlying(),
				f.getMaxQuantity(), f.getEffectiveFrom(), inForce, f.getChangedBy(), f.getNote(), f.getCreatedAt());
	}
}
