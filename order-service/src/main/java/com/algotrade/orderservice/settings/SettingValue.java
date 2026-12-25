package com.algotrade.orderservice.settings;

import java.time.Instant;

import org.hibernate.annotations.Immutable;

import com.algotrade.orderservice.mode.TradingMode;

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
 * One change to one setting, never updated or deleted: the table is both the current state and
 * its history. {@code value} null means "cleared: fall back to the next level". A row whose
 * {@code effectiveFrom} is still ahead is a pending change.
 * <p>
 * {@code mode}: a role's default is a LIVE value, and it is also the default of the role's traders on
 * paper. A trader's own value is for one side: LIVE or PAPER.
 */
@Entity
@Immutable
@Table(schema = "public", name = "setting_values")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SettingValue {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Enumerated(EnumType.STRING)
	@Column(name = "owner_type", nullable = false, length = 10)
	private OwnerType ownerType;

	@Column(name = "user_id")
	private Long userId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 5)
	private TradingMode mode;

	/** ROLE rows: the role the admin set it for, e.g. ROLE_TRADER. */
	@Column(name = "role_code", length = 50)
	private String roleCode;

	@Column(name = "setting_key", nullable = false, length = 80)
	private String settingKey;

	@Column(name = "scope_key", nullable = false, length = 30)
	private String scopeKey;

	@Column(length = 100)
	private String value;

	@Column(name = "effective_from", nullable = false)
	private Instant effectiveFrom;

	@Column(name = "changed_by", nullable = false)
	private long changedBy;

	@Column(length = 300)
	private String reason;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	private SettingValue(OwnerType ownerType, Long userId, TradingMode mode, String roleCode, String settingKey,
			String scopeKey, String value, Instant effectiveFrom, long changedBy, String reason, Instant createdAt) {
		this.ownerType = ownerType;
		this.userId = userId;
		this.mode = mode;
		this.roleCode = roleCode;
		this.settingKey = settingKey;
		this.scopeKey = scopeKey;
		this.value = value;
		this.effectiveFrom = effectiveFrom;
		this.changedBy = changedBy;
		this.reason = reason;
		this.createdAt = createdAt;
	}

	public static SettingValue role(String roleCode, String key, String scope, String value, Instant effectiveFrom,
			long adminId, String reason, Instant now) {
		return new SettingValue(OwnerType.ROLE, null, TradingMode.LIVE, roleCode, key, scope, value, effectiveFrom, adminId,
				reason, now);
	}

	public static SettingValue user(long userId, TradingMode mode, String key, String scope, String value,
			Instant effectiveFrom, String reason, Instant now) {
		return new SettingValue(OwnerType.USER, userId, mode, null, key, scope, value, effectiveFrom, userId, reason, now);
	}
}
