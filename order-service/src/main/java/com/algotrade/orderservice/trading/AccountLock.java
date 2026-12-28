package com.algotrade.orderservice.trading;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * A user's lock on one side (paper.account_locks or live.account_locks): the row every change to
 * their plans and orders on that side locks first. Nothing else is kept in it.
 */
@Entity
@Table(name = "account_locks")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AccountLock {

	@Id
	@Column(name = "user_id")
	private Long userId;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;
}
