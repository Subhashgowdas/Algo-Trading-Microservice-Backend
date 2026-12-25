package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

import org.hibernate.annotations.Immutable;

import com.algotrade.orderservice.broker.model.SettlementPrice;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.trading.InstrumentSnapshot;
import com.algotrade.orderservice.trading.SettlementType;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * How an expired future or option was settled (expiry_settlements, on its own side: paper or live), for
 * the audit: the contract as its plan's snapshot kept it, the price it settled at and where that came
 * from, what one unit was worth, the profit, and what the settlement cost. One row a plan, written once
 * with the rates of that moment.
 */
@Entity
@Immutable
@Table(name = "expiry_settlements")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ExpirySettlement implements Charged {

	/** What the exchange did with the position. */
	public enum Outcome {
		/** An option out of the money: worth nothing. */
		WORTHLESS,
		/** An index option bought, in the money: exercised, paid its intrinsic value in cash. */
		EXERCISED,
		/** An index option sold, in the money: assigned, its intrinsic value paid out in cash. */
		ASSIGNED,
		/** A future (or a commodity or currency contract), settled at the settlement price. */
		SETTLED,
		/** A stock future, or a stock option in the money: the shares are delivered. */
		DELIVERED
	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "plan_id", nullable = false)
	private long planId;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(name = "broker_code", nullable = false, length = 20)
	private String brokerCode;

	@Column(name = "rates_broker", length = 20)
	private String ratesBroker;

	@Column(nullable = false, length = 50)
	private String instrument;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 5)
	private Side side;

	@Column(length = 40)
	private String underlying;

	/** CE, PE or FUT, as the snapshot kept it. */
	@Column(name = "instrument_type", nullable = false, length = 3)
	private String instrumentType;

	@Column(nullable = false)
	private LocalDate expiry;

	/** Null for a future. */
	@Column(precision = 14, scale = 4)
	private BigDecimal strike;

	/** How it settled: the snapshot's rule, or the trader's word where it had none; null: not known. */
	@Enumerated(EnumType.STRING)
	@Column(name = "settlement_type", length = 8)
	private SettlementType settlementType;

	/** Whose list the snapshot came from, and when it was taken. */
	@Column(name = "snapshot_broker", nullable = false, length = 20)
	private String snapshotBroker;

	@Column(name = "snapshot_at", nullable = false)
	private Instant snapshotAt;

	/** What the price is the close of; null when the trader typed it. */
	@Column(length = 50)
	private String spot;

	@Column(name = "settle_price", nullable = false, precision = 14, scale = 4)
	private BigDecimal settlePrice;

	/** Where the price came from (Kite's day close of NSE:NIFTY 50 on 2026-12-29, typed by the trader). */
	@Column(name = "price_source", length = 120)
	private String priceSource;

	/** The exchange's close of a finished day, read from the broker; false when typed. */
	@Column(nullable = false)
	private boolean verified;

	/** The plan's average entry price. */
	@Column(name = "entry_price", precision = 14, scale = 4)
	private BigDecimal entryPrice;

	/** What one unit closed at: an option's intrinsic value, a future's settlement price. */
	@Column(nullable = false, precision = 14, scale = 4)
	private BigDecimal value;

	@Column(nullable = false)
	private int quantity;

	@Column(nullable = false, precision = 14, scale = 4)
	private BigDecimal multiplier;

	/** The plan's profit at the settlement, before charges. */
	@Column(name = "realized_pnl", nullable = false, precision = 16, scale = 2)
	private BigDecimal realizedPnl;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private Outcome outcome;

	@Column(nullable = false)
	private boolean manual;

	@Column(nullable = false, precision = 18, scale = 2)
	private BigDecimal turnover;

	@Column(nullable = false, precision = 14, scale = 2)
	private BigDecimal brokerage;

	@Column(nullable = false, precision = 14, scale = 2)
	private BigDecimal stt;

	@Column(name = "exchange_fee", nullable = false, precision = 14, scale = 2)
	private BigDecimal exchangeFee;

	@Column(name = "sebi_fee", nullable = false, precision = 14, scale = 2)
	private BigDecimal sebiFee;

	@Column(name = "stamp_duty", nullable = false, precision = 14, scale = 2)
	private BigDecimal stampDuty;

	@Column(nullable = false, precision = 14, scale = 2)
	private BigDecimal ipft;

	@Column(nullable = false, precision = 14, scale = 2)
	private BigDecimal gst;

	/** Null when not recorded. */
	@Column(precision = 14, scale = 2)
	private BigDecimal total;

	@Column(nullable = false)
	private boolean recorded;

	@Column(name = "rate_ids", length = 300)
	private String rateIds;

	@Column(length = 300)
	private String note;

	@Column(name = "settled_at", nullable = false)
	private Instant settledAt;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Override
	public ChargesCalculator.Breakdown breakdown() {
		return new ChargesCalculator.Breakdown(turnover, brokerage, stt, exchangeFee, sebiFee, stampDuty, ipft, BigDecimal.ZERO, gst,
				total == null ? BigDecimal.ZERO : total, List.of());
	}

	/** The position as it settled; its charges follow from {@link #charged} or {@link #notRecorded}. */
	record Settled(long planId, long userId, String brokerCode, String ratesBroker, String instrument, Side side,
			InstrumentSnapshot snapshot, SettlementType settlementType, SettlementPrice price, BigDecimal entryPrice,
			BigDecimal value, int quantity, BigDecimal multiplier, BigDecimal realizedPnl, Outcome outcome,
			boolean manual) {

		BigDecimal turnover() {
			return value.multiply(BigDecimal.valueOf(quantity)).multiply(multiplier).setScale(2, RoundingMode.HALF_UP);
		}
	}

	static ExpirySettlement charged(Settled s, ChargesCalculator.Breakdown b, String note, Instant now) {
		ExpirySettlement e = base(s, now);
		e.brokerage = b.brokerage();
		e.stt = b.stt();
		e.exchangeFee = b.exchange();
		e.sebiFee = b.sebi();
		e.stampDuty = b.stamp();
		e.ipft = b.ipft();
		e.gst = b.gst();
		e.total = b.total();
		e.recorded = true;
		e.rateIds = ids(b.rateIds());
		e.note = cut(note);
		return e;
	}

	static ExpirySettlement notRecorded(Settled s, String why, Instant now) {
		ExpirySettlement e = base(s, now);
		e.recorded = false;
		e.note = cut(why);
		return e;
	}

	private static ExpirySettlement base(Settled s, Instant now) {
		ExpirySettlement e = new ExpirySettlement();
		e.planId = s.planId();
		e.userId = s.userId();
		e.brokerCode = s.brokerCode();
		e.ratesBroker = s.ratesBroker();
		e.instrument = s.instrument();
		e.side = s.side();
		e.underlying = s.snapshot().underlying();
		e.instrumentType = s.snapshot().instrumentType();
		e.expiry = s.snapshot().expiry();
		e.strike = s.snapshot().strike();
		e.settlementType = s.settlementType();
		e.snapshotBroker = s.snapshot().broker();
		e.snapshotAt = s.snapshot().takenAt();
		e.spot = s.price().spot();
		e.settlePrice = s.price().price();
		e.priceSource = cut(s.price().source(), 120);
		e.verified = s.price().verified();
		e.entryPrice = s.entryPrice();
		e.value = s.value();
		e.quantity = s.quantity();
		e.multiplier = s.multiplier();
		e.realizedPnl = s.realizedPnl();
		e.outcome = s.outcome();
		e.manual = s.manual();
		e.turnover = s.turnover();
		BigDecimal zero = BigDecimal.ZERO.setScale(2);
		e.brokerage = zero;
		e.stt = zero;
		e.exchangeFee = zero;
		e.sebiFee = zero;
		e.stampDuty = zero;
		e.ipft = zero;
		e.gst = zero;
		e.settledAt = now;
		e.createdAt = now;
		return e;
	}

	private static String cut(String text) {
		return cut(text, 300);
	}

	private static String cut(String text, int most) {
		return text == null ? null : text.length() > most ? text.substring(0, most) : text;
	}

	private static String ids(List<Long> ids) {
		String text = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
		return text.isEmpty() ? null : cut(text);
	}
}
