package com.algotrade.orderservice.alerts;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.orderservice.alerts.PriceAlertDtos.AlertChange;
import com.algotrade.orderservice.alerts.PriceAlertDtos.NewAlert;
import com.algotrade.orderservice.alerts.PriceAlertDtos.PriceAlertView;
import com.algotrade.orderservice.alerts.PriceAlertDtos.Told;
import com.algotrade.orderservice.alerts.PriceAlertDtos.ToldPage;
import com.algotrade.orderservice.market.MarketNames;
import com.algotrade.orderservice.trading.BrokerSides;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;

/** The price alerts of the bound side (paper or live): each user's own, and what {@link PriceAlertWatch} makes of a price. */
@Service
public class PriceAlertService {

	private static final int PAGE = 200;
	/** One this young may still have an earlier one being committed: it is given at the next reading. */
	private static final Duration SETTLED = Duration.ofSeconds(5);

	private final PriceAlertRepository alerts;
	private final PriceAlertEventRepository events;
	private final BrokerSides sides;
	private final PriceAlertProperties settings;
	private final ApplicationEventPublisher publisher;
	private final Clock clock;

	public PriceAlertService(PriceAlertRepository alerts, PriceAlertEventRepository events, BrokerSides sides,
			PriceAlertProperties settings, ApplicationEventPublisher publisher, Clock clock) {
		this.alerts = alerts;
		this.events = events;
		this.sides = sides;
		this.settings = settings;
		this.publisher = publisher;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public List<PriceAlertView> all(long userId) {
		return alerts.findByUserIdOrderByIdDesc(userId).stream().map(PriceAlertView::of).toList();
	}

	/** The same instrument at the same price again turns that alert on: there are never two of it. */
	@Transactional
	public PriceAlertView create(long userId, NewAlert asked) {
		String broker = sides.brokerFor(asked.brokerCode());
		String instrument = MarketNames.normalize(asked.instrument());
		Instant now = clock.instant();
		PriceAlert same = alerts.findFirstByUserIdAndBrokerCodeAndInstrumentAndPrice(userId, broker, instrument, asked.price())
				.orElse(null);
		if (same != null) {
			same.watch(asked.price(), now);
			return PriceAlertView.of(alerts.saveAndFlush(same));
		}
		if (alerts.countByUserId(userId) >= settings.maxPerUser()) {
			throw new TradingException(TradingError.PRICE_ALERT_LIMIT, "You can keep up to " + settings.maxPerUser()
					+ " price alerts; delete one first.");
		}
		return PriceAlertView.of(alerts.saveAndFlush(new PriceAlert(userId, broker, instrument, asked.price(), now)));
	}

	@Transactional
	public PriceAlertView change(long userId, long id, AlertChange asked) {
		PriceAlert alert = owned(userId, id);
		boolean on = asked.active() != null ? asked.active() : asked.price() != null || alert.isActive();
		BigDecimal price = asked.price() == null ? alert.getPrice() : asked.price();
		boolean moved = price.compareTo(alert.getPrice()) != 0;
		if (moved) {
			alerts.findFirstByUserIdAndBrokerCodeAndInstrumentAndPrice(userId, alert.getBrokerCode(), alert.getInstrument(), price)
					.ifPresent(there -> { // moved onto another one: this one stays
						alerts.delete(there);
						alerts.flush();
					});
		}
		if (moved || on && !alert.isActive()) {
			alert.watch(price, clock.instant());
		}
		if (!on) {
			alert.pause(clock.instant());
		}
		return PriceAlertView.of(alerts.saveAndFlush(alert));
	}

	@Transactional
	public void delete(long userId, long id) {
		alerts.delete(owned(userId, id));
	}

	/**
	 * An alert's instrument is at {@code last} now. The first price only says from which side it is watched; one on the
	 * other side is a crossing: it is kept, and told after the commit.
	 */
	@Transactional
	public void seen(long id, BigDecimal last) {
		PriceAlert alert = alerts.findById(id).orElse(null); // deleted since
		if (alert == null || !alert.sees(last, clock.instant())) {
			return;
		}
		events.save(new PriceAlertEvent(alert));
		publisher.publishEvent(new PriceAlertTold(alert.getUserId(), PriceAlertView.of(alert)));
	}

	/** @param after the last {@link ToldPage#next}; null: start from now, with none */
	@Transactional(readOnly = true)
	public ToldPage toldAfter(Long after) {
		long from = after == null ? 0 : after;
		long end = Math.max(from, events.lastId(clock.instant().minus(SETTLED)));
		if (after == null || end == from) {
			return new ToldPage(List.of(), end);
		}
		List<PriceAlertEvent> found = events.findByIdGreaterThanAndIdLessThanEqualOrderById(from, end, Limit.of(PAGE));
		return new ToldPage(found.stream().map(Told::of).toList(), found.size() == PAGE ? found.getLast().getId() : end);
	}

	private PriceAlert owned(long userId, long id) {
		return alerts.findByIdAndUserId(id, userId)
				.orElseThrow(() -> new TradingException(TradingError.PRICE_ALERT_NOT_FOUND, "You have no such price alert."));
	}
}
