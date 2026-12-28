package com.algotrade.orderservice.reports;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.trading.BrokerSides;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.constraints.Size;

/**
 * What the trader's account was worth each day, on the side they are working on: {@link AccountValues}.
 * {@code from} and {@code to} are days (IST), at most 366; by default the last 30. A day the account could not
 * be read is left out.
 */
@RestController
public class AccountValueController {

	public record AccountValueView(LocalDate day, BigDecimal cash, BigDecimal usedMargin, BigDecimal positionsPnl,
			BigDecimal holdingsCost, BigDecimal holdingsValue, BigDecimal total, Instant readAt) {

		static AccountValueView of(AccountValue value) {
			Valuation v = value.getValuation();
			return new AccountValueView(value.getDay(), v.cash(), v.usedMargin(), v.positionsPnl(), v.holdingsCost(),
					v.holdingsValue(), v.total(), value.getReadAt());
		}
	}

	private final AccountValueRepository values;
	private final BrokerSides sides;
	private final Clock clock;

	public AccountValueController(AccountValueRepository values, BrokerSides sides, Clock clock) {
		this.values = values;
		this.sides = sides;
		this.clock = clock;
	}

	@GetMapping("/api/trading/account-values")
	@Transactional(readOnly = true)
	public List<AccountValueView> list(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
			@RequestParam(required = false) @Size(max = 20) String broker) {
		DayRange range = DayRange.last(30, from, to, LocalDate.now(clock));
		return values.findByUserIdAndBrokerCodeAndDayBetweenOrderByDay(user.userId(), sides.brokerFor(broker), range.from(),
				range.to()).stream().map(AccountValueView::of).toList();
	}
}
