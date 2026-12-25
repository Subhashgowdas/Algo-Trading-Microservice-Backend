package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

import org.hibernate.annotations.Immutable;

import com.algotrade.orderservice.trading.BrokerOrder;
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
 * What one fill paid (fill_charges, on its own side: paper or live). Worked out once, when it
 * filled, with the rates of that moment, and never again: a later change of rates leaves it as it is.
 * A delivery fill that met earlier opposite fills of the same scrip and day had that quantity
 * charged as intraday ({@link #intradayQuantity}); a later fill that meets it corrects it with a
 * {@link ChargeAdjustment}, never by changing this row.
 */
@Entity
@Immutable
@Table(name = "fill_charges")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class FillCharge implements Charged {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "order_id", nullable = false)
	private long orderId;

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
	@Column(length = 20)
	private Segment segment;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 4)
	private OrderSide side;

	@Column(nullable = false)
	private int quantity;

	/** How much of it was charged as intraday when recorded (bought and sold the same day). */
	@Column(name = "intraday_quantity", nullable = false)
	private int intradayQuantity;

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

	@Column(name = "filled_at", nullable = false)
	private Instant filledAt;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	/** Exchange units per quantity the turnover counted (MCX, CDS, BCD); 1 otherwise. */
	@Column(nullable = false, precision = 14, scale = 4)
	private BigDecimal multiplier = BigDecimal.ONE;

	@Override
	public ChargesCalculator.Breakdown breakdown() {
		return new ChargesCalculator.Breakdown(turnover, brokerage, stt, exchangeFee, sebiFee, stampDuty, ipft, dpCharge, gst,
				total == null ? BigDecimal.ZERO : total, List.of());
	}

	/** The same row, its turnover having counted {@code units} per quantity. */
	FillCharge multiplied(BigDecimal units) {
		this.multiplier = units == null ? BigDecimal.ONE : units;
		return this;
	}

	static FillCharge recorded(BrokerOrder order, String ratesBroker, Segment segment, BigDecimal price,
			ChargesCalculator.Breakdown b, int intradayQuantity, String note, Instant filledAt, Instant now) {
		FillCharge c = base(order, ratesBroker, segment, price, b.turnover(), intradayQuantity, filledAt, now);
		c.note = note;
		c.brokerage = b.brokerage();
		c.stt = b.stt();
		c.exchangeFee = b.exchange();
		c.sebiFee = b.sebi();
		c.stampDuty = b.stamp();
		c.ipft = b.ipft();
		c.dpCharge = b.dp();
		c.gst = b.gst();
		c.total = b.total();
		c.recorded = true;
		c.rateIds = ids(b.rateIds());
		return c;
	}

	static FillCharge notRecorded(BrokerOrder order, String ratesBroker, Segment segment, BigDecimal price,
			BigDecimal turnover, int intradayQuantity, String why, Instant filledAt, Instant now) {
		FillCharge c = base(order, ratesBroker, segment, price, turnover, intradayQuantity, filledAt, now);
		c.recorded = false;
		c.note = why.length() > 300 ? why.substring(0, 300) : why;
		return c;
	}

	private static FillCharge base(BrokerOrder order, String ratesBroker, Segment segment, BigDecimal price,
			BigDecimal turnover, int intradayQuantity, Instant filledAt, Instant now) {
		FillCharge c = new FillCharge();
		c.orderId = order.getId();
		c.planId = order.getPlanId();
		c.userId = order.getUserId();
		c.brokerCode = order.getBrokerCode();
		c.ratesBroker = ratesBroker;
		c.instrument = order.getInstrument();
		c.segment = segment;
		c.side = order.getSide();
		c.quantity = order.getQuantity();
		c.intradayQuantity = intradayQuantity;
		c.price = price;
		c.turnover = turnover;
		BigDecimal zero = BigDecimal.ZERO.setScale(2);
		c.brokerage = zero;
		c.stt = zero;
		c.exchangeFee = zero;
		c.sebiFee = zero;
		c.stampDuty = zero;
		c.ipft = zero;
		c.dpCharge = zero;
		c.gst = zero;
		c.filledAt = filledAt;
		c.createdAt = now;
		return c;
	}

	private static String ids(List<Long> ids) {
		String text = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
		return text.length() > 300 ? text.substring(0, 300) : text;
	}
}
