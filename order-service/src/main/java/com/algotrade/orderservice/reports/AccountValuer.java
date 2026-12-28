package com.algotrade.orderservice.reports;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerHolding;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.port.BrokerAccount;
import com.algotrade.orderservice.trading.BrokerSides;
import com.algotrade.orderservice.trading.PortfolioService;
import com.algotrade.orderservice.trading.TradingDtos.OwnPosition;
import com.algotrade.orderservice.trading.TradingDtos.PlanList;
import com.algotrade.orderservice.trading.TradingDtos.PlanView;

/**
 * Works out what an account is worth now. All of it is read, or nothing: without a price for a position or a
 * holding, or a broker login, there is no value (none is ever made up). Positions made outside AlgoTrade at a
 * live broker are not counted; the cash and shares they left behind are.
 */
@Component
class AccountValuer {

	private final BrokerSides sides;
	private final PortfolioService portfolio;
	private final Clock clock;

	AccountValuer(BrokerSides sides, PortfolioService portfolio, Clock clock) {
		this.sides = sides;
		this.portfolio = portfolio;
		this.clock = clock;
	}

	/** @throws BrokerDataException the broker could not be read */
	Optional<Valuation> value(long userId, String brokerCode) {
		BrokerAccount account = sides.broker(brokerCode).account();
		BigDecimal cash = account.availableFunds(userId, null);
		List<BrokerHolding> holdings = account.holdings(userId);
		Set<String> held = holdings.stream().map(BrokerHolding::instrument).collect(Collectors.toSet());
		List<OwnPosition> positions = portfolio.valued(userId, brokerCode).stream()
				.filter(p -> !(held.contains(p.instrument()) && delivered(p))).toList();
		if (holdings.stream().anyMatch(h -> h.lastPrice() == null || h.averagePrice() == null)
				|| positions.stream().anyMatch(p -> p.pnl() == null)) {
			return Optional.empty();
		}
		BigDecimal waiting = sum(portfolio.plans(userId, PlanList.OPEN).stream()
				.filter(p -> brokerCode.equals(p.brokerCode()) && p.entryFilledAt() == null).toList(), PlanView::margin);
		return Optional.of(Valuation.of(cash, waiting.add(sum(positions, OwnPosition::margin)), sum(positions, OwnPosition::pnl),
				sum(holdings, h -> h.averagePrice().multiply(units(h))), sum(holdings, h -> h.lastPrice().multiply(units(h)))));
	}

	/** Shares bought for delivery before today: they are among the holdings now, and must not count twice. */
	private boolean delivered(OwnPosition position) {
		return position.product() == Product.CNC && LocalDate.ofInstant(position.openedAt(), clock.getZone())
				.isBefore(LocalDate.now(clock));
	}

	private static BigDecimal units(BrokerHolding holding) {
		return BigDecimal.valueOf((long) holding.quantity() + holding.t1Quantity());
	}

	private static <T> BigDecimal sum(List<T> items, Function<T, BigDecimal> amount) {
		return items.stream().map(amount).reduce(BigDecimal.ZERO, BigDecimal::add);
	}
}
