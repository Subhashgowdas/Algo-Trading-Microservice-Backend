package com.algotrade.orderservice.settings;

import java.time.Instant;

import org.hibernate.annotations.Immutable;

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
 * An admin's lock on one setting, for one trader or for everyone holding a role. Live trading only:
 * paper rules are the trader's own. Never updated or deleted: a lock and its release are rows of
 * their own, the newest per owner, setting and scope in force.
 * <p>
 * {@code value} null pins the setting to the role's default (whatever it becomes); a value pins
 * exactly that value.
 */
@Entity
@Immutable
@Table(schema = "public", name = "setting_locks")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SettingLock {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Enumerated(EnumType.STRING)
	@Column(name = "owner_type", nullable = false, length = 10)
	private OwnerType ownerType;

	@Column(name = "user_id")
	private Long userId;

	@Column(name = "role_code", length = 50)
	private String roleCode;

	@Column(name = "setting_key", nullable = false, length = 80)
	private String settingKey;

	@Column(name = "scope_key", nullable = false, length = 30)
	private String scopeKey;

	/** False: the lock is released. */
	@Column(nullable = false)
	private boolean locked;

	@Column(length = 100)
	private String value;

	@Column(name = "changed_by", nullable = false)
	private long changedBy;

	@Column(length = 300)
	private String reason;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	private SettingLock(OwnerType ownerType, Long userId, String roleCode, String settingKey, String scopeKey,
			boolean locked, String value, long changedBy, String reason, Instant createdAt) {
		this.ownerType = ownerType;
		this.userId = userId;
		this.roleCode = roleCode;
		this.settingKey = settingKey;
		this.scopeKey = scopeKey;
		this.locked = locked;
		this.value = value;
		this.changedBy = changedBy;
		this.reason = reason;
		this.createdAt = createdAt;
	}

	/** @param value null: pinned to the role's default */
	public static SettingLock forUser(long userId, String key, String scope, boolean locked, String value, long adminId,
			String reason, Instant now) {
		return new SettingLock(OwnerType.USER, userId, null, key, scope, locked, locked ? value : null, adminId, reason,
				now);
	}

	/** @param value null: pinned to the role's default */
	public static SettingLock forRole(String roleCode, String key, String scope, boolean locked, String value,
			long adminId, String reason, Instant now) {
		return new SettingLock(OwnerType.ROLE, null, roleCode, key, scope, locked, locked ? value : null, adminId, reason,
				now);
	}
}
