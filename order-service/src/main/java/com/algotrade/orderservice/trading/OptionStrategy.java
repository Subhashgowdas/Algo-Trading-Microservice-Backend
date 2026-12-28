package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.discipline.StrategyDecision;
import com.algotrade.orderservice.discipline.StrategyRisk;

/**
 * Several options opened, watched and closed as one. Each leg is a {@link TradePlan} with its own orders; what is
 * one for all of them is here: the stop-loss and target on their combined profit, the margin and the risk. Its
 * state changes only through the methods below ({@link StrategyStatus}).
 */
@Entity
@Table(name = "option_strategies")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OptionStrategy {

	private static final int MESSAGE_LENGTH = 300;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(name = "broker_code", nullable = false, length = 20)
	private String brokerCode;

	@Column(nullable = false, length = 60)
	private String name;

	@Column(nullable = false, length = 40)
	private String underlying;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private Product product;

	/** The combined loss that closes every leg; null: its largest loss is known and accepted. */
	@Column(name = "stop_loss", precision = 16, scale = 2)
	private BigDecimal stopLoss;

	/** The combined profit that closes every leg; null: none. */
	@Column(precision = 16, scale = 2)
	private BigDecimal target;

	/** The most it can lose at expiry; null: not limited. */
	@Column(name = "max_loss", precision = 16, scale = 2)
	private BigDecimal maxLoss;

	@Column(name = "risk_amount", nullable = false, precision = 16, scale = 2)
	private BigDecimal riskAmount;

	@Column(nullable = false, precision = 16, scale = 2)
	private BigDecimal margin;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private StrategyStatus status;

	/** Why it is closing, or was never whole. */
	@Column(name = "status_message", length = MESSAGE_LENGTH)
	private String statusMessage;

	@Enumerated(EnumType.STRING)
	@Column(name = "exit_reason", length = 10)
	private ExitReason exitReason;

	@Column(name = "client_key", nullable = false, length = 64)
	private String clientKey;

	/** PLACING: whole by then, or closed again; CLOSING: when what is still open is tried again. */
	@Column(name = "due_at")
	private Instant dueAt;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	/** When its last leg filled; null: it was never whole. */
	@Column(name = "opened_at")
	private Instant openedAt;

	@Column(name = "closed_at")
	private Instant closedAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	private long version;

	/** @param dueAt when every leg must have filled */
	static OptionStrategy placed(long userId, StrategyDraft draft, StrategyDecision decision, String clientKey,
			Instant dueAt, Instant now) {
		OptionStrategy strategy = new OptionStrategy();
		strategy.userId = userId;
		strategy.brokerCode = draft.brokerCode();
		strategy.name = draft.name();
		strategy.underlying = draft.underlying();
		strategy.product = draft.product();
		strategy.stopLoss = draft.stopLoss();
		strategy.target = draft.target();
		strategy.maxLoss = decision.maxLoss();
		strategy.riskAmount = decision.risk();
		strategy.margin = decision.margin();
		strategy.status = StrategyStatus.PLACING;
		strategy.clientKey = clientKey;
		strategy.dueAt = dueAt;
		strategy.createdAt = now;
		strategy.updatedAt = now;
		return strategy;
	}

	/** Every leg has filled. */
	void opened(Instant now) {
		status = StrategyStatus.OPEN;
		openedAt = now;
		dueAt = null;
		updatedAt = now;
	}

	/** @param retryAt when what is still open then is tried again */
	void closing(ExitReason why, String message, Instant retryAt, Instant now) {
		status = StrategyStatus.CLOSING;
		exitReason = why;
		statusMessage = message.length() > MESSAGE_LENGTH ? message.substring(0, MESSAGE_LENGTH) : message;
		dueAt = retryAt;
		updatedAt = now;
	}

	void retryAt(Instant next, Instant now) {
		dueAt = next;
		updatedAt = now;
	}

	/**
	 * Nothing of it is left at the broker.
	 *
	 * @param why how its last leg closed, when nothing closed the strategy as a whole
	 */
	void ended(ExitReason why, Instant now) {
		status = openedAt == null ? StrategyStatus.FAILED : StrategyStatus.CLOSED;
		if (exitReason == null) {
			exitReason = why;
		}
		dueAt = null;
		closedAt = now;
		updatedAt = now;
	}

	/** New stop-loss and target (null: none). */
	void exitsAt(BigDecimal stopLoss, BigDecimal target, Instant now) {
		this.stopLoss = stopLoss;
		this.target = target;
		riskAmount = riskWith(stopLoss);
		updatedAt = now;
	}

	/** What it risks with {@code stopLoss} (null: none); null: nothing would limit it. */
	BigDecimal riskWith(BigDecimal stopLoss) {
		return StrategyRisk.limited(stopLoss, maxLoss);
	}

	/** Whether its combined profit has to be watched. */
	boolean isWatched() {
		return status == StrategyStatus.OPEN && (stopLoss != null || target != null);
	}
}
