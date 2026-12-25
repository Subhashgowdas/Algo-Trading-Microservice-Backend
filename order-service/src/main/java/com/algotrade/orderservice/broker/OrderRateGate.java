package com.algotrade.orderservice.broker;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * How fast orders go to a broker: a token bucket per broker and user, holding the broker's
 * {@link BrokerProfile#ordersPerSecond} and refilled at that rate. A burst up to that size goes at once;
 * after it each order waits for its token. One that would wait longer than {@code maxWait} is refused
 * before anything is sent, so the broker never sees more than its limit and never answers 429.
 * <p>
 * Orders are sent on virtual threads, outside any transaction: a wait holds no platform thread and no
 * database connection.
 */
@Component
public final class OrderRateGate {

	/** Sleeps; replaced in tests. */
	public interface Sleeper {
		void sleep(long nanos) throws InterruptedException;
	}

	private static final long SECOND = 1_000_000_000L;

	/** One broker login's tokens; {@code tokens} below 0 are orders already waiting. */
	private static final class Bucket {
		double tokens;
		long at;

		Bucket(int perSecond, long now) {
			this.tokens = perSecond;
			this.at = now;
		}
	}

	private record Key(String brokerCode, long userId) {}

	private final boolean open;
	private final long maxWaitNanos;
	private final LongSupplier nanoTime;
	private final Sleeper sleeper;
	private final ConcurrentHashMap<Key, Bucket> buckets = new ConcurrentHashMap<>();

	/** @param maxWait the longest an order waits for its turn ({@code app.trading.order-rate.max-wait}) */
	@Autowired
	public OrderRateGate(@Value("${app.trading.order-rate.max-wait:5s}") Duration maxWait) {
		this(maxWait, System::nanoTime, nanos -> Thread.sleep(Duration.ofNanos(nanos)));
	}

	OrderRateGate(Duration maxWait, LongSupplier nanoTime, Sleeper sleeper) {
		this(false, maxWait, nanoTime, sleeper);
	}

	private OrderRateGate(boolean open, Duration maxWait, LongSupplier nanoTime, Sleeper sleeper) {
		this.open = open;
		this.maxWaitNanos = maxWait.toNanos();
		this.nanoTime = nanoTime;
		this.sleeper = sleeper;
	}

	/** Never waits and never refuses: for tests that are not about the rate. */
	public static OrderRateGate open() {
		return new OrderRateGate(true, Duration.ZERO, System::nanoTime, nanos -> {});
	}

	/**
	 * Waits for this order's turn at {@code brokerCode} for {@code userId}.
	 *
	 * @return false when the wait would be longer than the gate allows (nothing taken, nothing to send)
	 */
	public boolean pass(String brokerCode, long userId, int perSecond) {
		if (perSecond < 1) {
			throw new IllegalArgumentException("A rate is at least 1 a second");
		}
		if (open) {
			return true;
		}
		Bucket bucket = buckets.computeIfAbsent(new Key(brokerCode, userId),
				k -> new Bucket(perSecond, nanoTime.getAsLong()));
		long wait;
		synchronized (bucket) {
			long now = Math.max(bucket.at, nanoTime.getAsLong());
			double refilled = (now - bucket.at) * (double) perSecond / SECOND;
			bucket.tokens = Math.min(perSecond, bucket.tokens + refilled);
			bucket.at = now;
			wait = bucket.tokens >= 1 ? 0 : (long) Math.ceil((1 - bucket.tokens) * SECOND / perSecond);
			if (wait > maxWaitNanos) {
				return false;
			}
			bucket.tokens -= 1;
		}
		if (wait > 0) {
			try {
				sleeper.sleep(wait);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				synchronized (bucket) {
					bucket.tokens += 1; // not sent: its token goes back
				}
				return false;
			}
		}
		return true;
	}
}
