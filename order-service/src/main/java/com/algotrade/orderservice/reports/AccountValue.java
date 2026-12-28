package com.algotrade.orderservice.reports;

import java.time.Instant;
import java.time.LocalDate;

import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** What one account was worth on one day (account_values, on its side): the day's last reading. */
@Entity
@Table(name = "account_values")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AccountValue {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(name = "broker_code", nullable = false, length = 20)
	private String brokerCode;

	@Column(nullable = false)
	private LocalDate day;

	@Embedded
	private Valuation valuation;

	@Column(name = "read_at", nullable = false)
	private Instant readAt;

	AccountValue(long userId, String brokerCode, LocalDate day) {
		this.userId = userId;
		this.brokerCode = brokerCode;
		this.day = day;
	}

	void read(Valuation valuation, Instant at) {
		this.valuation = valuation;
		this.readAt = at;
	}
}
