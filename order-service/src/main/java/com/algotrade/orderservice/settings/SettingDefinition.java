package com.algotrade.orderservice.settings;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * A setting that can be set: its type, limits and default. Rows come from migrations only, with
 * the code that enforces them; an admin may change only {@link #traderOverridable}.
 */
@Entity
@Table(name = "setting_definitions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SettingDefinition {

	/** Scope key meaning "all brokers". */
	public static final String ALL = "*";

	@Id
	@Column(name = "setting_key", length = 80)
	private String key;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private Category category;

	@Column(nullable = false, length = 120)
	private String label;

	@Column(nullable = false, length = 500)
	private String description;

	@Enumerated(EnumType.STRING)
	@Column(name = "value_type", nullable = false, length = 10)
	private ValueType valueType;

	@Column(length = 10)
	private String unit;

	@Column(length = 200)
	private String choices;

	/** Every value, a trader's included, must stay within min..max. */
	@Column(name = "min_value", precision = 18, scale = 4)
	private BigDecimal minValue;

	@Column(name = "max_value", precision = 18, scale = 4)
	private BigDecimal maxValue;

	/** Guard rail: a platform default must also stay within guardMin..guardMax. */
	@Column(name = "guard_min", precision = 18, scale = 4)
	private BigDecimal guardMin;

	@Column(name = "guard_max", precision = 18, scale = 4)
	private BigDecimal guardMax;

	@Column(name = "default_value", nullable = false, length = 100)
	private String defaultValue;

	@Enumerated(EnumType.STRING)
	@Column(name = "scope_type", nullable = false, length = 10)
	private ScopeType scopeType;

	@Column(name = "trader_overridable", nullable = false)
	private boolean traderOverridable;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private Loosening loosening;

	@Column(name = "display_order", nullable = false)
	private int displayOrder;

	@Version
	private long version;

	@Column(name = "updated_by")
	private Long updatedBy;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	/** For tests and future seeding code; production rows come from migrations. */
	public SettingDefinition(String key, Category category, ValueType valueType, String choices, BigDecimal minValue,
			BigDecimal maxValue, BigDecimal guardMin, BigDecimal guardMax, String defaultValue, ScopeType scopeType,
			boolean traderOverridable, Loosening loosening) {
		this.key = key;
		this.category = category;
		this.label = key;
		this.description = key;
		this.valueType = valueType;
		this.choices = choices;
		this.minValue = minValue;
		this.maxValue = maxValue;
		this.guardMin = guardMin;
		this.guardMax = guardMax;
		this.defaultValue = defaultValue;
		this.scopeType = scopeType;
		this.traderOverridable = traderOverridable;
		this.loosening = loosening;
		this.updatedAt = Instant.EPOCH;
	}

	public List<String> choiceList() {
		return choices == null ? List.of() : Arrays.stream(choices.split(",")).map(String::trim).toList();
	}

	public void setTraderOverridable(boolean traderOverridable, long adminId, Instant now) {
		this.traderOverridable = traderOverridable;
		this.updatedBy = adminId;
		this.updatedAt = now;
	}
}
