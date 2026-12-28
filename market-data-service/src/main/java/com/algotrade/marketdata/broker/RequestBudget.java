package com.algotrade.marketdata.broker;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import com.algotrade.marketdata.broker.MarketDataException.Reason;

/**
 * A broker's request limits, kept here so the broker never has to refuse (Fyers blocks an app for the rest of the
 * day after a few refusals). Per key (an API key): so many requests a second, evenly spaced; so many in any 60
 * seconds; so many a day.
 * <ul>
 *   <li><b>A page someone waits for</b> takes the next free slot, or is refused RATE_LIMITED when that is more than
 *       {@code maxWait} away.</li>
 *   <li><b>{@link BackgroundWork}</b> takes a slot only when one is free now, never one ahead of a page, and at
 *       most its share of the minute and of the day.</li>
 * </ul>
 * After a refusal all the same ({@link #pause}), nothing is sent until the pause is over. Runs on virtual threads,
 * so a wait holds no platform thread. The day's count starts again with the service.
 */
public final class RequestBudget {

	/** Most requests in each time; 0: no such limit. */
	public record Limits(int perSecond, int perMinute, int perDay) {

		public static Limits perSecond(int requests) {
			return new Limits(requests, 0, 0);
		}
	}

	/** Sleeps; replaced in tests. */
	public interface Sleeper {
		void sleep(long nanos) throws InterruptedException;
	}

	private static final long SECOND = 1_000_000_000L;
	private static final long MINUTE = 60 * SECOND;
	/** Background work gives up after this; what asked for it tries again later. */
	private static final long BACKGROUND_WAIT = 10 * MINUTE;

	private static final class Spent {
		long nextSlot = Long.MIN_VALUE;
		long pausedUntil = Long.MIN_VALUE;
		final Deque<Long> minute = new ArrayDeque<>();
		final Deque<Long> backgroundMinute = new ArrayDeque<>();
		LocalDate day;
		int today;
		int backgroundToday;
	}

	private final String broker;
	private final long maxWait;
	private final double backgroundShare;
	private final Clock clock;
	private final LongSupplier nanoTime;
	private final Sleeper sleeper;
	private final Map<String, Spent> spent = new ConcurrentHashMap<>();

	/**
	 * @param broker          its name, for the messages
	 * @param backgroundShare of the minute's and the day's requests, 0 to 1, that background work may use
	 */
	public RequestBudget(String broker, Duration maxWait, double backgroundShare, Clock clock) {
		this(broker, maxWait, backgroundShare, clock, System::nanoTime, nanos -> Thread.sleep(Duration.ofNanos(nanos)));
	}

	RequestBudget(String broker, Duration maxWait, double backgroundShare, Clock clock, LongSupplier nanoTime,
			Sleeper sleeper) {
		this.broker = broker;
		this.maxWait = maxWait.toNanos();
		this.backgroundShare = backgroundShare;
		this.clock = clock;
		this.nanoTime = nanoTime;
		this.sleeper = sleeper;
	}

	/** Waits until {@code key} may send its next request. @throws MarketDataException RATE_LIMITED */
	public void acquire(String key, Limits limits) {
		Spent s = spent.computeIfAbsent(key, k -> new Spent());
		if (BackgroundWork.running()) {
			acquireBehindOthers(s, limits);
			return;
		}
		long wait;
		synchronized (s) {
			requireDay(s, limits, false);
			long now = nanoTime.getAsLong();
			long at = earliest(s, limits, now, false);
			wait = at - now;
			if (wait > maxWait) {
				throw limited("request limit is reached; try again in " + Math.max(1, wait / SECOND) + " seconds.");
			}
			take(s, limits, at, false);
		}
		sleep(wait);
	}

	/** The broker refused {@code key} for too many requests: send nothing for a while. */
	public void pause(String key, Duration pause) {
		Spent s = spent.computeIfAbsent(key, k -> new Spent());
		synchronized (s) {
			s.pausedUntil = nanoTime.getAsLong() + pause.toNanos();
		}
	}

	private void acquireBehindOthers(Spent s, Limits limits) {
		long waited = 0;
		while (true) {
			long wait;
			synchronized (s) {
				requireDay(s, limits, true);
				long now = nanoTime.getAsLong();
				long at = earliest(s, limits, now, true);
				if (at <= now) {
					take(s, limits, at, true);
					return;
				}
				wait = at - now;
			}
			waited += wait;
			if (waited > BACKGROUND_WAIT) {
				throw limited("request limit is reached; this is read later.");
			}
			sleep(wait);
		}
	}

	private long earliest(Spent s, Limits limits, long now, boolean background) {
		long at = Math.max(now, Math.max(s.nextSlot, s.pausedUntil));
		at = Math.max(at, afterMinute(s.minute, limits.perMinute()));
		return background ? Math.max(at, afterMinute(s.backgroundMinute, share(limits.perMinute()))) : at;
	}

	/** When the last {@code most} requests no longer fall in one minute. */
	private static long afterMinute(Deque<Long> sent, int most) {
		if (most <= 0) {
			return Long.MIN_VALUE;
		}
		while (sent.size() > most) {
			sent.pollFirst();
		}
		return sent.size() < most ? Long.MIN_VALUE : sent.peekFirst() + MINUTE;
	}

	private void take(Spent s, Limits limits, long at, boolean background) {
		s.nextSlot = limits.perSecond() <= 0 ? at : at + SECOND / limits.perSecond();
		s.today++;
		if (limits.perMinute() > 0) {
			s.minute.addLast(at);
		}
		if (background) {
			s.backgroundToday++;
			if (limits.perMinute() > 0) {
				s.backgroundMinute.addLast(at);
			}
		}
	}

	private void requireDay(Spent s, Limits limits, boolean background) {
		LocalDate today = LocalDate.now(clock);
		if (!today.equals(s.day)) {
			s.day = today;
			s.today = 0;
			s.backgroundToday = 0;
		}
		if (limits.perDay() > 0 && (s.today >= limits.perDay() || background && s.backgroundToday >= share(limits.perDay()))) {
			throw limited("requests for today are used up; live prices go on.");
		}
	}

	private int share(int requests) {
		return requests <= 0 ? 0 : Math.max(1, (int) (requests * backgroundShare));
	}

	private MarketDataException limited(String why) {
		return new MarketDataException(Reason.RATE_LIMITED, broker + "'s " + why);
	}

	private void sleep(long nanos) {
		if (nanos <= 0) {
			return;
		}
		try {
			sleeper.sleep(nanos);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new MarketDataException(Reason.UNAVAILABLE, "Interrupted while waiting for " + broker + "'s request limit.");
		}
	}
}
