package com.algotrade.orderservice.contracts;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.orderservice.charges.Segment;
import com.algotrade.orderservice.discipline.Contract;
import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;
import com.algotrade.orderservice.instruments.InstrumentStore;
import com.algotrade.orderservice.paper.PaperExchange;
import com.algotrade.orderservice.paper.PaperPrices;
import com.algotrade.orderservice.trading.TradingException;

/**
 * Contract multipliers and freeze limits: what one quantity of a contract is worth, and the most one order
 * may hold. Brokers publish neither through their API (Kite shows the multiplier only on a position), so the
 * admin keeps both, effective-dated like charge rates. A plan reads them through {@link #contract}: paper with
 * its price feed broker's, so a paper trade is sized and valued as the same trade would be live.
 * <p>
 * The underlying is the {@code name} column of the broker's instrument list (CRUDEOIL for CRUDEOIL26JANFUT).
 */
@Service
public class ContractSpecs {

	/** Exchanges whose quantity is counted in contracts, each worth a multiplier of units. */
	public static final Set<String> MULTIPLIED = Set.of("MCX", "CDS", "BCD");

	static final Duration MAX_AHEAD = Duration.ofDays(366);
	static final Duration SLACK = Duration.ofMinutes(5);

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
	private final InstrumentStore instruments;
	private final PaperPrices paper;
	private final Clock clock;

	public ContractSpecs(ContractMultiplierRepository multipliers, FreezeLimitRepository freezeLimits,
			InstrumentStore instruments, PaperPrices paper, Clock clock) {
		this.multipliers = multipliers;
		this.freezeLimits = freezeLimits;
		this.instruments = instruments;
		this.paper = paper;
		this.clock = clock;
	}

	/**
	 * What {@code instrument} (EXCHANGE:SYMBOL) is at {@code brokerCode} now (PAPER: at its feed broker). An
	 * MCX, CDS or BCD contract whose multiplier is not kept comes back with a {@code problem}, never a guess.
	 */
	@Transactional(readOnly = true)
	public Contract contract(String brokerCode, String instrument) {
		String broker = brokerCode == null ? "" : brokerCode.trim().toUpperCase(Locale.ROOT);
		String ratesBroker = PaperExchange.CODE.equals(broker) ? paper.feedCode() : broker;
		String text = instrument == null ? "" : instrument.trim().toUpperCase(Locale.ROOT);
		int colon = text.indexOf(':');
		String exchange = Segment.exchangeOf(text);
		boolean multiplied = MULTIPLIED.contains(exchange);
		if (ratesBroker == null || ratesBroker.isBlank() || colon < 1) {
			return multiplied ? problem("Paper has no price feed broker (app.paper.price-feed), so the contract"
					+ " multiplier of " + text + " is unknown.") : Contract.PLAIN;
		}
		String underlying = instruments.find(ratesBroker, exchange, text.substring(colon + 1))
				.map(InstrumentView::name).map(n -> n.trim().toUpperCase(Locale.ROOT)).filter(n -> !n.isEmpty())
				.orElse(null);
		Instant now = clock.instant();
		BigDecimal multiplier = BigDecimal.ONE;
		if (multiplied) {
			if (underlying == null) {
				return problem(text + " is not on " + ratesBroker + "'s instrument list here, so its contract"
						+ " multiplier is unknown. Load the list and try again.");
			}
			Optional<ContractMultiplier> kept = multipliers
					.findByBrokerCodeAndExchangeAndUnderlyingAndEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(
							ratesBroker, exchange, underlying, now)
					.stream().findFirst();
			if (kept.isEmpty()) {
				return problem("No contract multiplier for " + underlying + " on " + exchange + " at " + ratesBroker
						+ ": one quantity is several units (Kite's positions show it as multiplier). An admin adds it"
						+ " in contracts.");
			}
			multiplier = kept.get().getMultiplier();
		}
		Set<String> keys = underlying == null ? Set.of(FreezeLimit.ANY) : Set.of(underlying, FreezeLimit.ANY);
		Optional<FreezeLimit> freeze = freezeLimits
				.findByBrokerCodeAndExchangeAndUnderlyingInAndEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(
						ratesBroker, exchange, keys, now)
				.stream()
				.min(Comparator.comparing((FreezeLimit f) -> FreezeLimit.ANY.equals(f.getUnderlying()) ? 1 : 0));
		// rows come newest first; min() keeps the first of the most specific, the newest of it
		return new Contract(multiplier, freeze.map(FreezeLimit::getMaxQuantity).orElse(null),
				freeze.map(f -> (FreezeLimit.ANY.equals(f.getUnderlying()) ? "every contract" : f.getUnderlying())
						+ " on " + exchange).orElse(null),
				null);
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
		if (!MULTIPLIED.contains(exchange)) {
			throw TradingException.invalid("CONTRACT_INVALID", "Multipliers are kept for MCX, CDS and BCD; "
					+ exchange + " counts quantity in units.");
		}
		BigDecimal value = body.multiplier();
		if (value == null || value.signum() <= 0 || value.scale() > 4 || value.compareTo(BigDecimal.valueOf(10_000_000)) > 0) {
			throw TradingException.invalid("CONTRACT_INVALID", "multiplier is above 0, at most 4 decimals.");
		}
		Instant now = clock.instant();
		Instant from = from(body.effectiveFrom(), now);
		ContractMultiplier saved = multipliers.save(ContractMultiplier.of(broker, exchange, underlying(body.underlying(), false),
				value, from, adminId, note(body.note()), now));
		return list(broker).multipliers().stream().filter(v -> v.id() == saved.getId()).findFirst()
				.orElseGet(() -> view(saved, false));
	}

	@Transactional
	public FreezeLimitView addFreezeLimit(long adminId, FreezeLimitRequest body) {
		String broker = broker(body.brokerCode());
		String exchange = exchange(body.exchange());
		if (body.maxQuantity() == null || body.maxQuantity() < 1) {
			throw TradingException.invalid("CONTRACT_INVALID", "maxQuantity is at least 1.");
		}
		Instant now = clock.instant();
		Instant from = from(body.effectiveFrom(), now);
		FreezeLimit saved = freezeLimits.save(FreezeLimit.of(broker, exchange, underlying(body.underlying(), true),
				body.maxQuantity(), from, adminId, note(body.note()), now));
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
			throw TradingException.invalid("CONTRACT_BACKDATED", "A change starts now or later: plans already decided"
					+ " keep what they were decided with.");
		}
		if (from.isAfter(now.plus(MAX_AHEAD))) {
			throw TradingException.invalid("CONTRACT_INVALID", "A change starts within a year.");
		}
		return from.isBefore(now) ? now : from;
	}

	private static String broker(String brokerCode) {
		String code = brokerCode == null ? "" : brokerCode.trim().toUpperCase(Locale.ROOT);
		if (!code.matches("[A-Z][A-Z0-9_]{1,19}") || PaperExchange.CODE.equals(code)) {
			throw TradingException.invalid("CONTRACT_INVALID", "Contracts are a live broker's; paper uses its feed"
					+ " broker's.");
		}
		return code;
	}

	private static String exchange(String exchange) {
		String code = exchange == null ? "" : exchange.trim().toUpperCase(Locale.ROOT);
		if (!code.matches("[A-Z]{2,6}")) {
			throw TradingException.invalid("CONTRACT_INVALID", "An exchange is 2-6 letters (MCX).");
		}
		return code;
	}

	private static String underlying(String underlying, boolean anyAllowed) {
		String name = underlying == null ? "" : underlying.trim().toUpperCase(Locale.ROOT);
		if (anyAllowed && FreezeLimit.ANY.equals(name)) {
			return name;
		}
		if (name.isEmpty() || name.length() > 40 || name.contains(":") || name.contains("*")) {
			throw TradingException.invalid("CONTRACT_INVALID", "The underlying is the instrument list's name"
					+ " (CRUDEOIL, NIFTY), at most 40 characters" + (anyAllowed ? ", or * for every one." : "."));
		}
		return name;
	}

	private static String note(String note) {
		String text = note == null ? null : note.trim();
		if (text != null && text.length() > 300) {
			throw TradingException.invalid("CONTRACT_INVALID", "A note is at most 300 characters.");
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
