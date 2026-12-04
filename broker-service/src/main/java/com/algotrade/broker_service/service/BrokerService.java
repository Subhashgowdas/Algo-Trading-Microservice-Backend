package com.algotrade.broker_service.service;

import java.util.List;
import java.util.Map;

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

/**
 * Single orchestrator port for all canonical broker operations.
 *
 * Resolves the active user either from {@link BrokerExecutionContext} (Java 25 ScopedValue,
 * for internal strategy workers/schedulers) or Spring's {@code SecurityContextHolder} (HTTP JWT).
 */
public interface BrokerService {

	// ---------- Session ----------

	void logout(String brokerName);

	// ---------- Core Order Operations ----------

	OrderResponse placeOrder(String brokerName, OrderRequest request);

	List<OrderResponse> placeAutoSliceOrder(String brokerName, OrderRequest request);

	OrderResponse modifyOrder(String brokerName, ModifyOrderRequest request);

	OrderResponse cancelOrder(String brokerName, CancelOrderRequest request);

	// ---------- Order Book, History & Trades ----------

	List<OrderHistoryItem> getOrders(String brokerName);

	List<OrderHistoryItem> getOrderHistory(String brokerName, String orderId);

	List<Trade> getTrades(String brokerName);

	List<Trade> getOrderTrades(String brokerName, String orderId);

	// ---------- GTT Operations ----------

	GttOrderResponse placeGttOrder(String brokerName, GttOrderRequest request);

	GttOrderResponse modifyGttOrder(String brokerName, GttOrderModifyRequest request);

	GttOrderResponse cancelGttOrder(String brokerName, GttCancelRequest request);

	List<GttOrderResponse> getGttOrders(String brokerName);

	GttOrderResponse getGttOrder(String brokerName, String gttId);

	// ---------- Portfolio & Funds ----------

	List<Position> getPositions(String brokerName);

	boolean convertPosition(String brokerName, ConvertPositionRequest request);

	List<Holding> getHoldings(String brokerName);

	List<Funds> getFunds(String brokerName);

	// ---------- Market Data, Instruments & Profile ----------

	Quote getQuote(String brokerName, String exchange, String symbol);

	Map<String, Quote> getQuotes(String brokerName, List<String> exchangeSymbols);

	List<Instrument> getInstruments(String brokerName);

	List<Instrument> getInstruments(String brokerName, String exchange);

	BrokerProfile getProfile(String brokerName);
}