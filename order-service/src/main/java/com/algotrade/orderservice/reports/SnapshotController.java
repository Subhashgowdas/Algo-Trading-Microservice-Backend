package com.algotrade.orderservice.reports;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;
import com.algotrade.security.AuthenticatedUser;

/**
 * The trader's daily results on the side they are working on (paper or live), as written after
 * each day. {@code from} and {@code to} are days (IST), at most 366 apart; by default the last 30.
 */
@RestController
@RequestMapping("/api/trading/snapshots")
public class SnapshotController {

	static final int MAX_DAYS = 366;

	public record SnapshotView(LocalDate day, String brokerCode, int trades, int wins, int losses,
			BigDecimal grossPnl, BigDecimal charges, BigDecimal netPnl, int fills, BigDecimal cashEnd,
			Instant writtenAt) {}

	private final DailySnapshotRepository snapshots;
	private final Clock clock;

	public SnapshotController(DailySnapshotRepository snapshots, Clock clock) {
		this.snapshots = snapshots;
		this.clock = clock;
	}

	@GetMapping
	@Transactional(readOnly = true)
	public List<SnapshotView> list(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
			@RequestParam(required = false) String broker) {
		LocalDate end = to != null ? to : LocalDate.now(clock);
		LocalDate start = from != null ? from : end.minusDays(29);
		if (start.isAfter(end) || ChronoUnit.DAYS.between(start, end) >= MAX_DAYS) {
			throw new TradingException(TradingError.INVALID_RANGE, "from is on or before to, at most " + MAX_DAYS + " days.");
		}
		return snapshots.findByUserIdAndDayBetweenOrderByDayAscBrokerCodeAsc(user.userId(), start, end).stream()
				.filter(s -> broker == null || broker.isBlank() || s.getBrokerCode().equalsIgnoreCase(broker.trim()))
				.map(s -> new SnapshotView(s.getDay(), s.getBrokerCode(), s.getTrades(), s.getWins(), s.getLosses(),
						s.getGrossPnl(), s.getCharges(), s.getNetPnl(), s.getFills(), s.getCashEnd(), s.getCreatedAt()))
				.toList();
	}
}
