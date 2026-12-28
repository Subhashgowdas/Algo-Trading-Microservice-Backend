package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.model.CancelRequest;
import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.orderservice.broker.model.GttReport;
import com.algotrade.orderservice.broker.model.GttRequest;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.port.GttOrders;

/**
 * A {@link ScriptedBroker} that also keeps GTTs, as Zerodha does: the test scripts each GTT call
 * (accept, refuse, time out placed or lost, throw) and makes them fire or end. Orders a GTT places
 * carry no tag and are known by the broker's id.
 */
public class ScriptedGttBroker extends ScriptedBroker implements GttOrders {

	/** A GTT at the broker. */
	public static final class Gtt {
		public final String id;
		public GttRequest request;
		public GttReport.Status status = GttReport.Status.ACTIVE;
		public String brokerStatus = "active";
		public int firedLeg = -1;
		public String orderId;
		public boolean orderRefused;

		Gtt(String id, GttRequest request) {
			this.id = id;
			this.request = request;
		}
	}

	private final Deque<Next> gttScript = new ArrayDeque<>();
	public final Map<String, Gtt> gtts = new LinkedHashMap<>();
	public final List<GttRequest> gttPlaced = new ArrayList<>();
	public final List<GttRequest> gttModified = new ArrayList<>();
	public final List<String> gttDeletes = new ArrayList<>();
	/** Orders the GTTs placed: broker id → report. */
	public final Map<String, BrokerOrderReport> gttOrders = new LinkedHashMap<>();
	public final java.util.Set<String> unlisted = new java.util.HashSet<>();
	public boolean gttLookupsFail;
	private int gttSequence;
	private int orderSequence;

	@Override
	protected Broker.Builder builder() {
		return super.builder().gtt(this);
	}

	public ScriptedGttBroker thenGtt(Next... next) {
		gttScript.addAll(List.of(next));
		return this;
	}

	@Override
	public SendResult placeGtt(GttRequest request) {
		gttPlaced.add(request);
		Next next = gttScript.isEmpty() ? Next.ACCEPT : gttScript.poll();
		String id = String.valueOf(1000 + (++gttSequence));
		return switch (next) {
			case ACCEPT -> {
				gtts.put(id, new Gtt(id, request));
				yield new SendResult.Accepted(id);
			}
			case REJECT -> new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Trigger too close to the last price");
			case TIMEOUT_PLACED -> {
				gtts.put(id, new Gtt(id, request));
				yield new SendResult.Unknown("read timed out");
			}
			case TIMEOUT_LOST -> new SendResult.Unknown("connect timed out");
			case THROW -> throw new IllegalStateException("socket closed");
		};
	}

	@Override
	public SendResult modifyGtt(String gttId, GttRequest request) {
		gttModified.add(request);
		Next next = gttScript.isEmpty() ? Next.ACCEPT : gttScript.poll();
		Gtt gtt = gtts.get(gttId);
		boolean active = gtt != null && gtt.status == GttReport.Status.ACTIVE;
		if (active && (next == Next.ACCEPT || next == Next.TIMEOUT_PLACED)) {
			gtt.request = request;
		}
		return switch (next) {
			case ACCEPT -> active ? new SendResult.Accepted(gttId)
					: new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "GTT is not active");
			case REJECT -> new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Invalid trigger");
			case TIMEOUT_PLACED, TIMEOUT_LOST -> new SendResult.Unknown("read timed out");
			case THROW -> throw new IllegalStateException("socket closed");
		};
	}

	@Override
	public SendResult deleteGtt(long userId, String gttId) {
		gttDeletes.add(gttId);
		Gtt gtt = gtts.get(gttId);
		if (gtt == null || gtt.status != GttReport.Status.ACTIVE) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "GTT is not active");
		}
		gtt.status = GttReport.Status.ENDED;
		gtt.brokerStatus = "deleted";
		return new SendResult.Accepted(gttId);
	}

	@Override
	public Optional<GttReport> findGtt(long userId, String gttId) {
		if (gttLookupsFail) {
			throw new IllegalStateException("broker unreachable");
		}
		return Optional.ofNullable(gtts.get(gttId)).map(this::report);
	}

	@Override
	public Optional<GttReport> findLike(GttRequest request, Instant since) {
		if (gttLookupsFail) {
			throw new IllegalStateException("broker unreachable");
		}
		return gtts.values().stream()
				.filter(g -> g.status == GttReport.Status.ACTIVE && g.request.equals(request))
				.findFirst().map(this::report);
	}

	@Override
	public Optional<BrokerOrderReport> findByBrokerOrderId(long userId, String brokerOrderId) {
		return Optional.ofNullable(gttOrders.get(brokerOrderId));
	}

	// ---------------------------------------------------------------- the broker acting

	/** The GTT's leg at {@code index} fires and places its limit order (OPEN), without telling anyone. */
	public String fire(String gttId, int index) {
		Gtt gtt = gtts.get(gttId);
		gtt.status = GttReport.Status.TRIGGERED;
		gtt.brokerStatus = "triggered";
		gtt.firedLeg = index;
		gtt.orderId = "G-ORD-" + (++orderSequence);
		GttRequest.Leg leg = gtt.request.legs().get(index);
		gttOrders.put(gtt.orderId, new BrokerOrderReport(gtt.orderId, null, OrderStatus.OPEN, null, "OPEN", null, null,
				leg.limit(), null));
		return gtt.orderId;
	}

	/** The GTT's leg fires but the broker refuses the order it tries to place. */
	public void fireRefused(String gttId, int index) {
		Gtt gtt = gtts.get(gttId);
		gtt.status = GttReport.Status.TRIGGERED;
		gtt.brokerStatus = "triggered";
		gtt.firedLeg = index;
		gtt.orderRefused = true;
	}

	/** The GTT ends at the broker without firing (expired, rejected, deleted on the broker's site). */
	public void end(String gttId, String brokerStatus) {
		Gtt gtt = gtts.get(gttId);
		gtt.status = GttReport.Status.ENDED;
		gtt.brokerStatus = brokerStatus;
	}

	/** The broker shows that the GTT fired, but not which order it placed. */
	public void fireUnnamed(String gttId) {
		Gtt gtt = gtts.get(gttId);
		gtt.status = GttReport.Status.UNCLEAR;
		gtt.brokerStatus = "TRIGGERED";
	}

	/** The broker's list no longer has the GTT, and it does not say why. */
	public void unlist(String gttId) {
		gtts.get(gttId).status = GttReport.Status.UNCLEAR;
		unlisted.add(gttId);
	}

	/** An order a GTT placed fills, and the broker reports it (no tag). */
	public void fillById(String orderId, String price) {
		pushById(orderId, OrderStatus.FILLED, new BigDecimal(price));
	}

	public void pushById(String orderId, OrderStatus status, BigDecimal price) {
		BrokerOrderReport was = gttOrders.get(orderId);
		BrokerOrderReport now = new BrokerOrderReport(orderId, null, status, price, status.name(),
				status == OrderStatus.CANCELLED ? "Cancelled" : null, null, was.limitPrice(), null);
		gttOrders.put(orderId, now);
		listener.onUpdate(CODE, TradingHarness.USER, now);
	}

	@Override
	public SendResult cancel(com.algotrade.orderservice.broker.model.CancelRequest request) {
		BrokerOrderReport gttOrder = gttOrders.get(request.brokerOrderId());
		if (gttOrder == null) {
			return super.cancel(request);
		}
		cancels.add(request.brokerOrderId());
		cancelRequests.add(request);
		if (gttOrder.status() != OrderStatus.OPEN) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Order is not open");
		}
		pushById(request.brokerOrderId(), OrderStatus.CANCELLED, null);
		return new SendResult.Accepted(request.brokerOrderId());
	}

	private GttReport report(Gtt g) {
		if (unlisted.contains(g.id)) {
			return new GttReport(g.id, g.status, "not listed", List.of());
		}
		List<GttReport.Leg> legs = new ArrayList<>();
		for (int i = 0; i < g.request.legs().size(); i++) {
			GttRequest.Leg leg = g.request.legs().get(i);
			boolean fired = i == g.firedLeg;
			legs.add(new GttReport.Leg(leg.trigger(), leg.limit(), fired, fired && !g.orderRefused ? g.orderId : null,
					fired && g.orderRefused, fired && g.orderRefused ? "Insufficient holdings" : null));
		}
		return new GttReport(g.id, g.status, g.brokerStatus, legs);
	}
}
