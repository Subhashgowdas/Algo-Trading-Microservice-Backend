package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

import org.hibernate.annotations.Immutable;

import com.algotrade.orderservice.trading.OrderSide;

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
 * A correction of an earlier fill's charges (charge_adjustments, on its own side), made when a later
 * fill of the same scrip and day met it: shares bought and sold the same day are not delivered, so
 * that quantity pays intraday charges, not the delivery charges it paid; and the DP charge is given
 * back once no shares leave the demat that day. Each amount is the change (negative: given back).
 * The earlier fill's own row never changes; this is written once.
 */
@Entity
@Immutable
@Table(name = "charge_adjustments")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ChargeAdjustment implements Charged {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/** The earlier fill corrected. */
	@Column(name = "order_id", nullable = false)
	private long orderId;

	/** The later fill that met it. */
	@Column(name = "caused_by_order_id", nullable = false)
	private long causedByOrderId;

	/** The corrected fill's plan. */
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
	@Column(nullable = false, length = 4)
	private OrderSide side;

	/** The quantity now charged as intraday (0: only the DP given back). */
	@Column(nullable = false)
	private int quantity;

	@Column(nullable = false, precision = 14, scale = 2)
	private BigDecimal price;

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

	@Column(name = "dp_charge", nullable = false, precision = 14, scale = 2)
	private BigDecimal dpCharge;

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

	/** When the later fill filled. */
	@Column(nullable = false)
	private Instant at;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Override
	public ChargesCalculator.Breakdown breakdown() {
		return new ChargesCalculator.Breakdown(turnover, brokerage, stt, exchangeFee, sebiFee, stampDuty, ipft, dpCharge, gst,
				total == null ? BigDecimal.ZERO : total, List.of());
	}

	static ChargeAdjustment recorded(FillCharge of, long causedBy, int quantity, ChargesCalculator.Breakdown change,
			String note, Instant at, Instant now) {
		ChargeAdjustment a = base(of, causedBy, quantity, change.turnover(), note, at, now);
		a.brokerage = change.brokerage();
		a.stt = change.stt();
		a.exchangeFee = change.exchange();
		a.sebiFee = change.sebi();
		a.stampDuty = change.stamp();
		a.ipft = change.ipft();
		a.dpCharge = change.dp();
		a.gst = change.gst();
		a.total = change.total();
		a.recorded = true;
		String ids = change.rateIds().stream().map(String::valueOf).collect(Collectors.joining(","));
		a.rateIds = ids.length() > 300 ? ids.substring(0, 300) : ids;
		return a;
	}

	static ChargeAdjustment notRecorded(FillCharge of, long causedBy, int quantity, BigDecimal turnover, String why,
			Instant at, Instant now) {
		ChargeAdjustment a = base(of, causedBy, quantity, turnover, why, at, now);
		a.recorded = false;
		return a;
	}

	private static ChargeAdjustment base(FillCharge of, long causedBy, int quantity, BigDecimal turnover, String note,
			Instant at, Instant now) {
		ChargeAdjustment a = new ChargeAdjustment();
		a.orderId = of.getOrderId();
		a.causedByOrderId = causedBy;
		a.planId = of.getPlanId();
		a.userId = of.getUserId();
		a.brokerCode = of.getBrokerCode();
		a.ratesBroker = of.getRatesBroker();
		a.instrument = of.getInstrument();
		a.side = of.getSide();
		a.quantity = quantity;
		a.price = of.getPrice();
		a.turnover = turnover;
		BigDecimal zero = BigDecimal.ZERO.setScale(2);
		a.brokerage = zero;
		a.stt = zero;
		a.exchangeFee = zero;
		a.sebiFee = zero;
		a.stampDuty = zero;
		a.ipft = zero;
		a.dpCharge = zero;
		a.gst = zero;
		a.note = note == null || note.length() <= 300 ? note : note.substring(0, 300);
		a.at = at;
		a.createdAt = now;
		return a;
	}
}
