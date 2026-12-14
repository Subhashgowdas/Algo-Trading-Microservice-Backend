package com.algotrade.broker_service.serviceImpl;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import com.algotrade.broker_service.brokerAdapter.BrokerAdapter;
import com.algotrade.broker_service.cache.InstrumentListCache;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.factory.BrokerAdapterFactory;
import com.algotrade.broker_service.model.BrokerCredentials;
import com.algotrade.broker_service.model.BrokerProfile;
import com.algotrade.broker_service.model.CancelOrderRequest;
import com.algotrade.broker_service.model.ConvertPositionRequest;
import com.algotrade.broker_service.model.Funds;
import com.algotrade.broker_service.model.GttCancelRequest;
import com.algotrade.broker_service.model.GttOrderModifyRequest;
import com.algotrade.broker_service.model.GttOrderRequest;
import com.algotrade.broker_service.model.GttOrderResponse;
import com.algotrade.broker_service.model.Holding;
import com.algotrade.broker_service.model.Instrument;
import com.algotrade.broker_service.model.ModifyOrderRequest;
import com.algotrade.broker_service.model.OrderHistoryItem;
import com.algotrade.broker_service.model.OrderRequest;
import com.algotrade.broker_service.model.OrderResponse;
import com.algotrade.broker_service.model.Position;
import com.algotrade.broker_service.model.Quote;
import com.algotrade.broker_service.model.Trade;
import com.algotrade.broker_service.service.BrokerExecutionContext;
import com.algotrade.broker_service.service.BrokerService;
import com.algotrade.broker_service.service.CredentialService;

/**
 * Enterprise stateless orchestrator for all broker operations.
 *
 * Responsibilities:
 *  - Resolves user identity from {@link BrokerExecutionContext} (Java 25 ScopedValue)
 *    or Spring {@link SecurityContextHolder} (HTTP JWT).
 *  - Performs pre-flight session validation via {@link CredentialService#getActiveCredentials}
 *    so expired 6:00 AM tokens fail fast before hitting any broker.
 *  - Resolves the target {@link BrokerAdapter} in O(1) via {@link BrokerAdapterFactory}.
 *
 * Note: Per-broker CircuitBreaker, per-bucket RateLimiter, and read-only Retry are
 * enforced inside {@code AbstractBrokerAdapter} + {@code BrokerResilienceRegistry},
 * avoiding any shared-breaker blast radius or double-wrapping.
 */
@Service
public class BrokerServiceImpl implements BrokerService {

	private static final Logger log = LoggerFactory.getLogger(BrokerServiceImpl.class);

	private final CredentialService credentialService;
	private final BrokerAdapterFactory adapterFactory;
	private final InstrumentListCache instruments;

	public BrokerServiceImpl(
			CredentialService credentialService,
			BrokerAdapterFactory adapterFactory,
			InstrumentListCache instruments) {
		this.credentialService = Objects.requireNonNull(credentialService, "credentialService must not be null");
		this.adapterFactory = Objects.requireNonNull(adapterFactory, "adapterFactory must not be null");
		this.instruments = Objects.requireNonNull(instruments, "instruments must not be null");
	}

	// ───────────────────────────────────────────────────────────────
	// Session
	// ───────────────────────────────────────────────────────────────

	/**
	 * Ends the broker session. The stored session is always forgotten, even when it has already
	 * expired or the broker cannot be reached: a user must always be able to log out. The broker is
	 * only told when the session is still live.
	 */
	@Override
	public void logout(String brokerName) {
		long userId = BrokerExecutionContext.currentUserId();
		BrokerAdapter adapter = adapterFactory.getAdapter(brokerName);
		String code = adapter.getBrokerName();

		credentialService.findCredentials(userId, code)
				.filter(credentials -> credentials.hasValidAccessToken(0))
				.ifPresent(credentials -> {
					try {
						adapter.logout(credentials);
					} catch (BrokerException ex) {
						log.warn("Broker logout call failed for broker={} ({}); clearing the stored session anyway",
								code, ex.getErrorCode());
					}
				});
		credentialService.clearSession(userId, code);
		log.info("Logged out broker session for broker={}", code);
	}

	// ───────────────────────────────────────────────────────────────
	// Core Order Operations
	// ───────────────────────────────────────────────────────────────

	@Override
	public OrderResponse placeOrder(String brokerName, OrderRequest request) {
		ResolvedCall ctx = resolve(brokerName);
		log.info("Placing {} {} order on {} (symbol={}, qty={}, tag={})",
				request.transactionType(), request.orderType(), ctx.adapter().getBrokerName(),
				request.symbol(), request.quantity(), request.tag());
		return ctx.adapter().placeOrder(request, ctx.credentials());
	}

	@Override
	public List<OrderResponse> placeAutoSliceOrder(String brokerName, OrderRequest request) {
		ResolvedCall ctx = resolve(brokerName);
		log.info("Placing auto-slice {} order on {} (symbol={}, qty={}, tag={})",
				request.transactionType(), ctx.adapter().getBrokerName(),
				request.symbol(), request.quantity(), request.tag());
		return ctx.adapter().placeAutoSliceOrder(request, ctx.credentials());
	}

	@Override
	public OrderResponse modifyOrder(String brokerName, ModifyOrderRequest request) {
		ResolvedCall ctx = resolve(brokerName);
		log.info("Modifying orderId={} on {}", request.orderId(), ctx.adapter().getBrokerName());
		return ctx.adapter().modifyOrder(request, ctx.credentials());
	}

	@Override
	public OrderResponse cancelOrder(String brokerName, CancelOrderRequest request) {
		ResolvedCall ctx = resolve(brokerName);
		log.info("Cancelling orderId={} on {}", request.orderId(), ctx.adapter().getBrokerName());
		return ctx.adapter().cancelOrder(request, ctx.credentials());
	}

	// ───────────────────────────────────────────────────────────────
	// Order Book, Lifecycle History & Executed Trades
	// ───────────────────────────────────────────────────────────────

	@Override
	public List<OrderHistoryItem> getOrders(String brokerName) {
		ResolvedCall ctx = resolve(brokerName);
		return ctx.adapter().getOrders(ctx.credentials());
	}

	@Override
	public List<OrderHistoryItem> getOrderHistory(String brokerName, String orderId) {
		ResolvedCall ctx = resolve(brokerName);
		return ctx.adapter().getOrderHistory(orderId, ctx.credentials());
	}

	@Override
	public List<Trade> getTrades(String brokerName) {
		ResolvedCall ctx = resolve(brokerName);
		return ctx.adapter().getTrades(ctx.credentials());
	}

	@Override
	public List<Trade> getOrderTrades(String brokerName, String orderId) {
		ResolvedCall ctx = resolve(brokerName);
		return ctx.adapter().getOrderTrades(orderId, ctx.credentials());
	}

	// ───────────────────────────────────────────────────────────────
	// GTT Operations
	// ───────────────────────────────────────────────────────────────

	@Override
	public GttOrderResponse placeGttOrder(String brokerName, GttOrderRequest request) {
		ResolvedCall ctx = resolve(brokerName);
		log.info("Placing {} GTT on {} (symbol={}, tag={})",
				request.type(), ctx.adapter().getBrokerName(), request.symbol(), request.tag());
		return ctx.adapter().placeGttOrder(request, ctx.credentials());
	}

	@Override
	public GttOrderResponse modifyGttOrder(String brokerName, GttOrderModifyRequest request) {
		ResolvedCall ctx = resolve(brokerName);
		log.info("Modifying gttId={} on {}", request.gttId(), ctx.adapter().getBrokerName());
		return ctx.adapter().modifyGttOrder(request, ctx.credentials());
	}

	@Override
	public GttOrderResponse cancelGttOrder(String brokerName, GttCancelRequest request) {
		ResolvedCall ctx = resolve(brokerName);
		log.info("Cancelling gttId={} on {}", request.gttId(), ctx.adapter().getBrokerName());
		return ctx.adapter().cancelGttOrder(request, ctx.credentials());
	}

	@Override
	public List<GttOrderResponse> getGttOrders(String brokerName) {
		ResolvedCall ctx = resolve(brokerName);
		return ctx.adapter().getGttOrders(ctx.credentials());
	}

	@Override
	public GttOrderResponse getGttOrder(String brokerName, String gttId) {
		ResolvedCall ctx = resolve(brokerName);
		return ctx.adapter().getGttOrder(gttId, ctx.credentials());
	}

	// ───────────────────────────────────────────────────────────────
	// Portfolio & Funds
	// ───────────────────────────────────────────────────────────────

	@Override
	public List<Position> getPositions(String brokerName) {
		ResolvedCall ctx = resolve(brokerName);
		return ctx.adapter().getPositions(ctx.credentials());
	}

	@Override
	public boolean convertPosition(String brokerName, ConvertPositionRequest request) {
		ResolvedCall ctx = resolve(brokerName);
		log.info("Converting position on {} (symbol={}, {} -> {}, qty={})",
				ctx.adapter().getBrokerName(), request.symbol(),
				request.oldProduct(), request.newProduct(), request.quantity());
		return ctx.adapter().convertPosition(request, ctx.credentials());
	}

	@Override
	public List<Holding> getHoldings(String brokerName) {
		ResolvedCall ctx = resolve(brokerName);
		return ctx.adapter().getHoldings(ctx.credentials());
	}

	@Override
	public List<Funds> getFunds(String brokerName) {
		ResolvedCall ctx = resolve(brokerName);
		return ctx.adapter().getFunds(ctx.credentials());
	}

	// ───────────────────────────────────────────────────────────────
	// Market Data, Instruments & Profile
	// ───────────────────────────────────────────────────────────────

	@Override
	public Quote getQuote(String brokerName, String exchange, String symbol) {
		ResolvedCall ctx = resolve(brokerName);
		return ctx.adapter().getQuote(exchange, symbol, ctx.credentials());
	}

	@Override
	public Map<String, Quote> getQuotes(String brokerName, List<String> exchangeSymbols) {
		ResolvedCall ctx = resolve(brokerName);
		return ctx.adapter().getQuotes(exchangeSymbols, ctx.credentials());
	}

	@Override
	public List<Instrument> getInstruments(String brokerName) {
		String code = adapterFactory.getAdapter(brokerName).getBrokerName();
		return instruments.get(code, null, () -> {
			ResolvedCall ctx = resolve(code);
			return ctx.adapter().getInstruments(ctx.credentials());
		});
	}

	/** Once per instrument day per broker and exchange, shared by all users (see {@link InstrumentListCache}). */
	@Override
	public List<Instrument> getInstruments(String brokerName, String exchange) {
		String code = adapterFactory.getAdapter(brokerName).getBrokerName();
		return instruments.get(code, exchange, () -> {
			ResolvedCall ctx = resolve(code);
			return ctx.adapter().getInstruments(exchange, ctx.credentials());
		});
	}

	@Override
	public BrokerProfile getProfile(String brokerName) {
		ResolvedCall ctx = resolve(brokerName);
		return ctx.adapter().getProfile(ctx.credentials());
	}

	// ───────────────────────────────────────────────────────────────
	// Private Resolution Helpers
	// ───────────────────────────────────────────────────────────────

	private record ResolvedCall(BrokerAdapter adapter, BrokerCredentials credentials) {}

	private ResolvedCall resolve(String brokerName) {
		long userId = BrokerExecutionContext.currentUserId();
		BrokerAdapter adapter = adapterFactory.getAdapter(brokerName);
		BrokerCredentials credentials = credentialService.getActiveCredentials(userId, adapter.getBrokerName());
		return new ResolvedCall(adapter, credentials);
	}
}