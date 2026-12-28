package com.algotrade.orderservice.trading;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.config.MarketHoursProperties;
import com.algotrade.orderservice.config.MarketHoursProperties.Special;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.discipline.MarketSession;

/** When each exchange trades: its hours, weekends, holidays and special sessions ({@code app.trading.hours}). */
@Component
public class MarketHours {

	/** Longer than any run of holidays and weekends. */
	private static final int DAYS_AHEAD = 15;

	private record Hours(LocalTime open, LocalTime close) {}

	private final MarketHoursProperties settings;
	private final Map<LocalDate, Hours> special;
	private final ZoneId zone;

	public MarketHours(MarketHoursProperties settings, TradingProperties trading) {
		this.settings = settings;
		this.special = settings.special().stream()
				.collect(Collectors.toMap(Special::day, day -> new Hours(day.open(), day.close())));
		this.zone = trading.zone();
	}

	/** Whether {@code instrument}'s exchange trades now; false for one whose hours are not known. */
	public boolean isOpen(String instrument, Instant now) {
		return session(instrument, false, now).filter(MarketSession::open).isPresent();
	}

	/**
	 * The session of {@code instrument}'s exchange now, or empty when its hours are not known.
	 *
	 * @param practice a simulated broker, which fills while the market is closed too
	 */
	public Optional<MarketSession> session(String instrument, boolean practice, Instant now) {
		return Exchange.ofInstrument(instrument).map(Enum::name).filter(settings.opens()::containsKey)
				.flatMap(exchange -> session(exchange, now.atZone(zone))
						.map(at -> new MarketSession(at.open, at.changeAt.toInstant(), practice)));
	}

	private record Now(boolean open, ZonedDateTime changeAt) {}

	private Optional<Now> session(String exchange, ZonedDateTime now) {
		LocalDate today = now.toLocalDate();
		for (int ahead = 0; ahead <= DAYS_AHEAD; ahead++) {
			LocalDate day = today.plusDays(ahead);
			Hours hours = hours(exchange, day);
			if (hours == null) {
				continue;
			}
			Function<LocalTime, ZonedDateTime> at = time -> day.atTime(time).atZone(zone);
			if (now.isBefore(at.apply(hours.open()))) {
				return Optional.of(new Now(false, at.apply(hours.open())));
			}
			if (now.isBefore(at.apply(hours.close()))) {
				return Optional.of(new Now(true, at.apply(hours.close())));
			}
		}
		return Optional.empty();
	}

	/** Null on a day without trading. */
	private Hours hours(String exchange, LocalDate day) {
		Hours own = special.get(day);
		if (own != null) {
			return own;
		}
		boolean weekend = day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY;
		boolean holiday = settings.holidays().contains(day) && !settings.openOnHolidays().contains(exchange);
		return weekend || holiday ? null : new Hours(settings.opens().get(exchange), settings.closes().get(exchange));
	}
}
