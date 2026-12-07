package com.algotrade.broker_service.zerodhaBrokerAdapterImpl;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import com.algotrade.broker_service.brokerAdapter.core.AbstractBrokerAdapter;
import com.algotrade.broker_service.brokerAdapter.core.BrokerResilienceRegistry;
import com.algotrade.broker_service.brokerAdapter.core.GenericBrokerMetadata.Canonical;
import com.algotrade.broker_service.brokerAdapter.core.GenericBrokerMetadata.Dictionary;
import com.algotrade.broker_service.brokerAdapter.core.GenericBrokerMetadata.EndpointAction;
import com.algotrade.broker_service.brokerAdapter.core.GenericBrokerMetadata.EndpointGroup;
import com.algotrade.broker_service.brokerAdapter.core.GenericBrokerMetadata.PositionType;
import com.algotrade.broker_service.brokerAdapter.core.GenericBrokerMetadata.Status;
import com.algotrade.broker_service.dto.BrokerTokenResponse;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.broker_service.model.BrokerCredentials;
import com.algotrade.broker_service.model.BrokerProfile;
import com.algotrade.broker_service.model.CancelOrderRequest;
import com.algotrade.broker_service.model.ConvertPositionRequest;
import com.algotrade.broker_service.model.Funds;
import com.algotrade.broker_service.model.GttCancelRequest;
import com.algotrade.broker_service.model.GttLeg;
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
import com.algotrade.broker_service.model.QuoteDepthLevel;
import com.algotrade.broker_service.model.Trade;
import com.algotrade.broker_service.security.util.Hashes;
import com.algotrade.broker_service.service.BrokerRegistryService;
import com.algotrade.broker_service.zerodhaBrokerAdapterImpl.ZerodhaConstants.ErrorType;
import com.algotrade.broker_service.zerodhaBrokerAdapterImpl.ZerodhaConstants.Field;
import com.algotrade.broker_service.zerodhaBrokerAdapterImpl.ZerodhaConstants.Param;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Production Zerodha Kite Connect v3 adapter built on {@link AbstractBrokerAdapter}.
 *
 * Uses {@code GenericBrokerMetadata} for all shared metadata keys and
 * {@code ZerodhaConstants} for all Kite Connect v3–specific wire constants.
 */
@Component
public class ZerodhaAdapter extends AbstractBrokerAdapter {

	public ZerodhaAdapter(
			@Qualifier("brokerRestClient") RestClient brokerRestClient,
			@Qualifier("bulkDataRestClient") RestClient bulkDataRestClient,
			ObjectMapper objectMapper,
			BrokerRegistryService brokerRegistryService,
			BrokerResilienceRegistry resilienceRegistry) {
		super(brokerRestClient, bulkDataRestClient, objectMapper, brokerRegistryService, resilienceRegistry);
	}

	@Override
	public String getBrokerName() {
		return ZerodhaConstants.BROKER_CODE;
	}

	// ───────────────────────────────────────────────────────────────
	// Auth Headers & OAuth Session Lifecycle
	// ───────────────────────────────────────────────────────────────

	@Override
	protected void applyAuthHeaders(HttpHeaders headers, BrokerCredentials credentials) {
		headers.set(ZerodhaConstants.KITE_VERSION_HEADER, ZerodhaConstants.KITE_VERSION);
		headers.set(HttpHeaders.AUTHORIZATION,
				ZerodhaConstants.AUTH_TOKEN_PREFIX + credentials.apiKey() + ":" + credentials.accessToken());
	}

	@Override
	public String getAuthorizationUrl(String apiKey, String redirectUri, String state) {
		UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(config().authUrl())
				.queryParam(Param.VERSION, ZerodhaConstants.KITE_VERSION)
				.queryParam(Param.API_KEY, apiKey)
				// Kite appends redirect_params (a URL-encoded query string) to the redirect URL.
				.queryParam(Param.REDIRECT_PARAMS,
						UriUtils.encodeQueryParam(Param.STATE + "=" + state, StandardCharsets.UTF_8));
		if (redirectUri != null && !redirectUri.isBlank()) {
			builder.queryParam(Param.REDIRECT_URI, redirectUri);
		}
		return builder.build().toUriString();
	}

	@Override
	public BrokerTokenResponse exchangeRequestToken(
			String requestToken,
			String apiKey,
			String apiSecret,
			String redirectUri) {

		String checksum = Hashes.sha256Hex(apiKey + requestToken + apiSecret);

		MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
		body.add(Param.API_KEY, apiKey);
		body.add(Param.REQUEST_TOKEN, requestToken);
		body.add(Param.CHECKSUM, checksum);

		JsonNode response = executeUnauthenticatedEndpoint(
				EndpointGroup.AUTH,
				EndpointAction.TOKEN_EXCHANGE,
				body,
				MediaType.APPLICATION_FORM_URLENCODED,
				Map.of(ZerodhaConstants.KITE_VERSION_HEADER, ZerodhaConstants.KITE_VERSION)
				);

		String accessToken = textOrNull(response.path(Field.DATA).path(Param.ACCESS_TOKEN));
		if (accessToken == null || accessToken.isBlank()) {
			throw BrokerException.builder(ErrorCode.SESSION_EXPIRED, "Invalid token payload returned from Zerodha")
			.brokerCode(ZerodhaConstants.BROKER_CODE)
			.build();
		}

		return new BrokerTokenResponse(accessToken, nextSixAmIstEpochMillis());
	}

	@Override
	public void logout(BrokerCredentials credentials) {
		Map<String, String> query = Map.of(
				Param.API_KEY, credentials.apiKey(),
				Param.ACCESS_TOKEN, credentials.accessToken()
				);
		executeEndpoint(EndpointGroup.AUTH, EndpointAction.LOGOUT, Map.of(), query, null, null, credentials, null);
	}

	// ───────────────────────────────────────────────────────────────
	// Core Order Operations
	// ───────────────────────────────────────────────────────────────

	@Override
	public OrderResponse placeOrder(OrderRequest request, BrokerCredentials credentials) {
		validateOrder(request);

		String brokerVariety = toBroker(Dictionary.VARIETIES, request.variety());
		MultiValueMap<String, String> body = buildOrderFormBody(request, false);

		JsonNode response = executeEndpoint(
				EndpointGroup.ORDERS,
				EndpointAction.PLACE,
				Map.of(Param.VARIETY, brokerVariety),
				Map.of(),
				body,
				MediaType.APPLICATION_FORM_URLENCODED,
				credentials,
				request.tag()
				);

		String orderId = textOrNull(response.path(Field.DATA).path(Field.ORDER_ID));
		return OrderResponse.builder()
				.orderId(orderId)
				.correlationId(request.tag())
				.status(Status.OPEN)
				.filledQuantity(0)
				.pendingQuantity(request.quantity())
				.message("Order placed")
				.orderTimestamp(System.currentTimeMillis())
				.build();
	}

	@Override
	public List<OrderResponse> placeAutoSliceOrder(OrderRequest request, BrokerCredentials credentials) {
		validateOrder(request);

		String brokerVariety = toBroker(Dictionary.VARIETIES, request.variety());
		MultiValueMap<String, String> body = buildOrderFormBody(request, true);

		JsonNode response = executeEndpoint(
				EndpointGroup.ORDERS,
				EndpointAction.PLACE,
				Map.of(Param.VARIETY, brokerVariety),
				Map.of(),
				body,
				MediaType.APPLICATION_FORM_URLENCODED,
				credentials,
				request.tag()
				);

		long now = System.currentTimeMillis();
		JsonNode dataNode = response.path(Field.DATA);
		List<OrderResponse> results = new ArrayList<>();

		if (dataNode.isArray()) {
			for (JsonNode slice : dataNode) {
				String sliceOrderId = textOrNull(slice.path(Field.ORDER_ID));
				if (sliceOrderId != null) {
					results.add(OrderResponse.builder()
							.orderId(sliceOrderId)
							.correlationId(request.tag())
							.status(Status.OPEN)
							.filledQuantity(0)
							.pendingQuantity(0)
							.message("Auto-slice order placed")
							.orderTimestamp(now)
							.build());
				} else {
					JsonNode errNode = slice.path(Field.ERROR);
					String errType = textOrNull(errNode.path(Field.ERROR_TYPE));
					String errMsg = textOrNull(errNode.path(Field.MESSAGE));
					ErrorCode canonicalErr = classifyKiteError(errType, errMsg, errNode.path(Field.CODE).asInt(400));
					results.add(OrderResponse.builder()
							.correlationId(request.tag())
							.status(Status.REJECTED)
							.filledQuantity(0)
							.pendingQuantity(0)
							.errorCode(canonicalErr.name())
							.message(errMsg != null ? errMsg : "Auto-slice leg rejected")
							.orderTimestamp(now)
							.build());
				}
			}
		} else {
			String singleOrderId = textOrNull(dataNode.path(Field.ORDER_ID));
			results.add(OrderResponse.builder()
					.orderId(singleOrderId)
					.correlationId(request.tag())
					.status(Status.OPEN)
					.filledQuantity(0)
					.pendingQuantity(request.quantity())
					.message("Order placed")
					.orderTimestamp(now)
					.build());
		}

		return List.copyOf(results);
	}

	@Override
	public OrderResponse modifyOrder(ModifyOrderRequest request, BrokerCredentials credentials) {
		validateModifyOrder(request);

		String brokerVariety = toBroker(Dictionary.VARIETIES, request.variety());
		MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
		if (request.orderType() != null && !request.orderType().isBlank()) {
			body.add(Param.ORDER_TYPE, toBroker(Dictionary.ORDER_TYPES, request.orderType()));
		}
		if (request.quantity() != null) {
			body.add(Param.QUANTITY, String.valueOf(request.quantity()));
		}
		if (request.price() != null) {
			body.add(Param.PRICE, String.valueOf(request.price()));
		}
		if (request.triggerPrice() != null) {
			body.add(Param.TRIGGER_PRICE, String.valueOf(request.triggerPrice()));
		}
		if (request.validity() != null && !request.validity().isBlank()) {
			body.add(Param.VALIDITY, toBroker(Dictionary.VALIDITIES, request.validity()));
		}
		if (request.discloseQuantity() != null) {
			body.add(Param.DISCLOSED_QUANTITY, String.valueOf(request.discloseQuantity()));
		}

		JsonNode response = executeEndpoint(
				EndpointGroup.ORDERS,
				EndpointAction.MODIFY,
				Map.of(Param.VARIETY, brokerVariety, Param.ORDER_ID, request.orderId()),
				Map.of(),
				body,
				MediaType.APPLICATION_FORM_URLENCODED,
				credentials,
				request.orderId()
				);

		String orderId = textOrDefault(response.path(Field.DATA).path(Field.ORDER_ID), request.orderId());
		return OrderResponse.builder()
				.orderId(orderId)
				.status(Status.OPEN)
				.message("Order modified")
				.orderTimestamp(System.currentTimeMillis())
				.build();
	}

	@Override
	public OrderResponse cancelOrder(CancelOrderRequest request, BrokerCredentials credentials) {
		validateCancelOrder(request);

		String brokerVariety = toBroker(Dictionary.VARIETIES, request.variety());
		Map<String, String> queryParams = (request.parentOrderId() != null && !request.parentOrderId().isBlank())
				? Map.of(Param.PARENT_ORDER_ID, request.parentOrderId())
						: Map.of();

		JsonNode response = executeEndpoint(
				EndpointGroup.ORDERS,
				EndpointAction.CANCEL,
				Map.of(Param.VARIETY, brokerVariety, Param.ORDER_ID, request.orderId()),
				queryParams,
				null,
				null,
				credentials,
				request.orderId()
				);

		String orderId = textOrDefault(response.path(Field.DATA).path(Field.ORDER_ID), request.orderId());
		return OrderResponse.builder()
				.orderId(orderId)
				.parentOrderId(request.parentOrderId())
				.status(Status.CANCELLED)
				.message("Order cancelled")
				.orderTimestamp(System.currentTimeMillis())
				.build();
	}

	// ───────────────────────────────────────────────────────────────
	// Order Book, Lifecycle History & Executed Trades
	// ───────────────────────────────────────────────────────────────

	@Override
	public List<OrderHistoryItem> getOrders(BrokerCredentials credentials) {
		JsonNode response = executeEndpoint(EndpointGroup.ORDERS, EndpointAction.ORDER_BOOK, credentials);
		return mapOrderHistoryList(response.path(Field.DATA));
	}

	@Override
	public List<OrderHistoryItem> getOrderHistory(String orderId, BrokerCredentials credentials) {
		JsonNode response = executeEndpoint(
				EndpointGroup.ORDERS, EndpointAction.HISTORY, Map.of(Param.ORDER_ID, orderId), credentials);
		return mapOrderHistoryList(response.path(Field.DATA));
	}

	@Override
	public List<Trade> getTrades(BrokerCredentials credentials) {
		JsonNode response = executeEndpoint(EndpointGroup.ORDERS, EndpointAction.TRADES_ALL, credentials);
		return mapTradeList(response.path(Field.DATA));
	}

	@Override
	public List<Trade> getOrderTrades(String orderId, BrokerCredentials credentials) {
		JsonNode response = executeEndpoint(
				EndpointGroup.ORDERS, EndpointAction.TRADES_BY_ORDER, Map.of(Param.ORDER_ID, orderId), credentials);
		return mapTradeList(response.path(Field.DATA));
	}

	// ───────────────────────────────────────────────────────────────
	// GTT Operations (Full Lifecycle)
	// ───────────────────────────────────────────────────────────────

	@Override
	public GttOrderResponse placeGttOrder(GttOrderRequest request, BrokerCredentials credentials) {
		validateGttOrder(request);
		MultiValueMap<String, String> body = buildGttFormBody(request);

		JsonNode response = executeEndpoint(
				EndpointGroup.GTT,
				EndpointAction.PLACE,
				Map.of(),
				Map.of(),
				body,
				MediaType.APPLICATION_FORM_URLENCODED,
				credentials,
				request.tag()
				);

		String triggerId = textOrNull(response.path(Field.DATA).path(Field.TRIGGER_ID));
		return GttOrderResponse.builder()
				.success(true)
				.triggerId(triggerId)
				.correlationId(request.tag())
				.status(Status.ACTIVE)
				.type(request.type().trim().toUpperCase(Locale.ROOT))
				.legs(request.legs())
				.build();
	}

	@Override
	public GttOrderResponse modifyGttOrder(GttOrderModifyRequest request, BrokerCredentials credentials) {
		if (request == null || request.gttId() == null || request.gttId().isBlank()) {
			throw BrokerException.builder(ErrorCode.VALIDATION_ERROR, "gttId is required for GTT modification")
			.brokerCode(ZerodhaConstants.BROKER_CODE)
			.build();
		}
		validateGttOrder(request.request());
		MultiValueMap<String, String> body = buildGttFormBody(request.request());

		JsonNode response = executeEndpoint(
				EndpointGroup.GTT,
				EndpointAction.MODIFY,
				Map.of(Param.ID, request.gttId()),
				Map.of(),
				body,
				MediaType.APPLICATION_FORM_URLENCODED,
				credentials,
				request.request().tag()
				);

		String triggerId = textOrDefault(response.path(Field.DATA).path(Field.TRIGGER_ID), request.gttId());
		return GttOrderResponse.builder()
				.success(true)
				.triggerId(triggerId)
				.correlationId(request.request().tag())
				.status(Status.ACTIVE)
				.type(request.request().type().trim().toUpperCase(Locale.ROOT))
				.legs(request.request().legs())
				.build();
	}

	@Override
	public GttOrderResponse cancelGttOrder(GttCancelRequest request, BrokerCredentials credentials) {
		if (request == null || request.gttId() == null || request.gttId().isBlank()) {
			throw BrokerException.builder(ErrorCode.VALIDATION_ERROR, "gttId is required for GTT cancellation")
			.brokerCode(ZerodhaConstants.BROKER_CODE)
			.build();
		}

		JsonNode response = executeEndpoint(
				EndpointGroup.GTT,
				EndpointAction.DELETE,
				Map.of(Param.ID, request.gttId()),
				Map.of(),
				null,
				null,
				credentials,
				request.gttId()
				);

		String triggerId = textOrDefault(response.path(Field.DATA).path(Field.TRIGGER_ID), request.gttId());
		return GttOrderResponse.builder()
				.success(true)
				.triggerId(triggerId)
				.status(Status.DELETED)
				.build();
	}

	@Override
	public List<GttOrderResponse> getGttOrders(BrokerCredentials credentials) {
		JsonNode response = executeEndpoint(EndpointGroup.GTT, EndpointAction.LIST, credentials);
		JsonNode data = response.path(Field.DATA);
		if (!data.isArray()) {
			return Collections.emptyList();
		}
		List<GttOrderResponse> list = new ArrayList<>();
		for (JsonNode node : data) {
			list.add(mapGttNode(node));
		}
		return List.copyOf(list);
	}

	@Override
	public GttOrderResponse getGttOrder(String gttId, BrokerCredentials credentials) {
		JsonNode response = executeEndpoint(
				EndpointGroup.GTT, EndpointAction.GET_SINGLE, Map.of(Param.ID, gttId), credentials);
		return mapGttNode(response.path(Field.DATA));
	}

	// ───────────────────────────────────────────────────────────────
	// Portfolio: Positions, Holdings & Segmented Funds
	// ───────────────────────────────────────────────────────────────

	@Override
	public List<Position> getPositions(BrokerCredentials credentials) {
		JsonNode response = executeEndpoint(EndpointGroup.PORTFOLIO, EndpointAction.POSITIONS, credentials);
		JsonNode netPositions = response.path(Field.DATA).path(Field.NET);
		if (!netPositions.isArray()) {
			return Collections.emptyList();
		}

		List<Position> positions = new ArrayList<>();
		for (JsonNode node : netPositions) {
			int netQty = node.path(Param.QUANTITY).asInt(0);
			String positionType = netQty > 0
					? PositionType.LONG
							: (netQty < 0 ? PositionType.SHORT : PositionType.CLOSED);

			positions.add(Position.builder()
					.symbol(textOrNull(node.path(Param.TRADINGSYMBOL)))
					.exchange(toCanonical(Dictionary.EXCHANGES, textOrNull(node.path(Param.EXCHANGE))))
					.instrumentToken(textOrNull(node.path(Field.INSTRUMENT_TOKEN)))
					.product(toCanonical(Dictionary.PRODUCTS, textOrNull(node.path(Param.PRODUCT))))
					.positionType(positionType)
					.netQuantity(netQty)
					.buyQuantity(node.path(Field.BUY_QUANTITY).asInt(0))
					.sellQuantity(node.path(Field.SELL_QUANTITY).asInt(0))
					.carryForwardQuantity(intOrNull(node, Field.OVERNIGHT_QUANTITY))
					.dayBuyQuantity(intOrNull(node, Field.DAY_BUY_QUANTITY))
					.daySellQuantity(intOrNull(node, Field.DAY_SELL_QUANTITY))
					.averagePrice(node.path(Field.AVERAGE_PRICE).asDouble(0.0))
					.buyAveragePrice(doubleOrNull(node, Field.BUY_PRICE))
					.sellAveragePrice(doubleOrNull(node, Field.SELL_PRICE))
					.buyValue(doubleOrNull(node, Field.BUY_VALUE))
					.sellValue(doubleOrNull(node, Field.SELL_VALUE))
					.netValue(doubleOrNull(node, Field.VALUE))
					.lastPrice(doubleOrNull(node, Param.LAST_PRICE))
					.closePrice(doubleOrNull(node, Field.CLOSE_PRICE))
					.m2m(doubleOrNull(node, Field.M2M))
					.profitAndLoss(doubleOrNull(node, Field.PNL))
					.realizedProfitAndLoss(doubleOrNull(node, Field.REALISED))
					.unrealizedProfitAndLoss(doubleOrNull(node, Field.UNREALISED))
					.multiplier(intOrNull(node, Field.MULTIPLIER))
					.build());
		}
		return List.copyOf(positions);
	}

	@Override
	public boolean convertPosition(ConvertPositionRequest request, BrokerCredentials credentials) {
		validateConvertPosition(request);

		MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
		body.add(Param.TRADINGSYMBOL, request.symbol().trim());
		body.add(Param.EXCHANGE, toBroker(Dictionary.EXCHANGES, request.exchange()));
		body.add(Param.TRANSACTION_TYPE, toBroker(Dictionary.TRANSACTION_TYPES, request.transactionType()));
		body.add(Param.POSITION_TYPE, toBroker(Dictionary.POSITION_TYPES, request.positionType()));
		body.add(Param.QUANTITY, String.valueOf(request.quantity()));
		body.add(Param.OLD_PRODUCT, toBroker(Dictionary.PRODUCTS, request.oldProduct()));
		body.add(Param.NEW_PRODUCT, toBroker(Dictionary.PRODUCTS, request.newProduct()));

		JsonNode response = executeEndpoint(
				EndpointGroup.PORTFOLIO,
				EndpointAction.CONVERT_POSITION,
				Map.of(),
				Map.of(),
				body,
				MediaType.APPLICATION_FORM_URLENCODED,
				credentials,
				null
				);
		return response.path(Field.DATA).asBoolean(true);
	}

	@Override
	public List<Holding> getHoldings(BrokerCredentials credentials) {
		JsonNode response = executeEndpoint(EndpointGroup.PORTFOLIO, EndpointAction.HOLDINGS, credentials);
		JsonNode data = response.path(Field.DATA);
		if (!data.isArray()) {
			return Collections.emptyList();
		}

		List<Holding> holdings = new ArrayList<>();
		for (JsonNode node : data) {
			int settledQty = node.path(Param.QUANTITY).asInt(0);
			int t1Qty = node.path(Field.T1_QUANTITY).asInt(0);
			int usedQty = node.path(Field.USED_QUANTITY).asInt(0);
			int collateralQty = node.path(Field.COLLATERAL_QUANTITY).asInt(0);
			int totalQty = settledQty + t1Qty;
			int availableQty = Math.max(0, totalQty - usedQty - collateralQty);

			holdings.add(Holding.builder()
					.symbol(textOrNull(node.path(Param.TRADINGSYMBOL)))
					.exchange(toCanonical(Dictionary.EXCHANGES, textOrNull(node.path(Param.EXCHANGE))))
					.instrumentToken(textOrNull(node.path(Field.INSTRUMENT_TOKEN)))
					.isin(textOrNull(node.path(Field.ISIN)))
					.product(toCanonical(Dictionary.PRODUCTS, textOrDefault(node.path(Param.PRODUCT), Canonical.PRODUCT_CNC)))
					.totalQuantity(totalQty)
					.availableQuantity(availableQty)
					.t1Quantity(t1Qty)
					.dpQuantity(settledQty)
					.usedQuantity(usedQty)
					.collateralQuantity(collateralQty)
					.authorisedQuantity(intOrNull(node, Field.AUTHORISED_QUANTITY))
					.averagePrice(node.path(Field.AVERAGE_PRICE).asDouble(0.0))
					.lastPrice(node.path(Param.LAST_PRICE).asDouble(0.0))
					.closePrice(doubleOrNull(node, Field.CLOSE_PRICE))
					.profitAndLoss(node.path(Field.PNL).asDouble(0.0))
					.dayChange(doubleOrNull(node, Field.DAY_CHANGE))
					.dayChangePercentage(doubleOrNull(node, Field.DAY_CHANGE_PERCENTAGE))
					.collateralType(textOrNull(node.path(Field.COLLATERAL_TYPE)))
					.discrepancy(boolOrNull(node, Field.DISCREPANCY))
					.build());
		}
		return List.copyOf(holdings);
	}

	@Override
	public List<Funds> getFunds(BrokerCredentials credentials) {
		JsonNode response = executeEndpoint(EndpointGroup.AUTH, EndpointAction.MARGINS_ALL, credentials);
		JsonNode data = response.path(Field.DATA);
		long now = System.currentTimeMillis();

		List<Funds> fundsList = new ArrayList<>();
		for (var entry : data.properties()) {
			String canonicalSegment = toCanonical(Dictionary.SEGMENTS, entry.getKey());
			addSegmentFundsIfPresent(fundsList, canonicalSegment, entry.getValue(), now);
		}
		return List.copyOf(fundsList);
	}

	// ───────────────────────────────────────────────────────────────
	// Market Data, Instruments & Account Profile
	// ───────────────────────────────────────────────────────────────

	@Override
	public Quote getQuote(String exchange, String symbol, BrokerCredentials credentials) {
		String key = toBroker(Dictionary.EXCHANGES, exchange) + ":" + symbol.trim();
		Map<String, Quote> quotes = getQuotes(List.of(key), credentials);
		Quote quote = quotes.get(key);
		if (quote == null) {
			throw BrokerException.builder(ErrorCode.QUOTE_NOT_AVAILABLE, "Quote not available for " + key)
			.brokerCode(ZerodhaConstants.BROKER_CODE)
			.build();
		}
		return quote;
	}

	@Override
	public Map<String, Quote> getQuotes(List<String> exchangeSymbols, BrokerCredentials credentials) {
		if (exchangeSymbols == null || exchangeSymbols.isEmpty()) {
			return Collections.emptyMap();
		}
		int maxBatch = config().capabilities().marketDataLimits().maxQuoteInstruments();
		if (exchangeSymbols.size() > maxBatch) {
			throw BrokerException.builder(
					ErrorCode.VALIDATION_ERROR,
					"Zerodha quote batch limit is " + maxBatch + " instruments, got " + exchangeSymbols.size())
			.brokerCode(ZerodhaConstants.BROKER_CODE)
			.build();
		}

		JsonNode response = executeEndpoint(
				EndpointGroup.MARKET_DATA,
				EndpointAction.QUOTE,
				Map.of(),
				Map.of(Param.QUOTE_INSTRUMENT, exchangeSymbols),
				null,
				null,
				credentials,
				null
				);

		JsonNode data = response.path(Field.DATA);
		Map<String, Quote> result = new LinkedHashMap<>();
		for (var entry : data.properties()) {
			String compositeKey = entry.getKey();
			JsonNode q = entry.getValue();

			String[] parts = compositeKey.split(":", 2);
			String canonicalExch = parts.length == 2 ? toCanonical(Dictionary.EXCHANGES, parts[0]) : null;
			String sym = parts.length == 2 ? parts[1] : compositeKey;

			List<QuoteDepthLevel> bids = mapDepthLevels(q.path(Field.DEPTH).path(Field.BUY));
			List<QuoteDepthLevel> asks = mapDepthLevels(q.path(Field.DEPTH).path(Field.SELL));
			QuoteDepthLevel topBid = bids.isEmpty() ? null : bids.get(0);
			QuoteDepthLevel topAsk = asks.isEmpty() ? null : asks.get(0);

			JsonNode ohlc = q.path(Field.OHLC);
			double ltp = q.path(Param.LAST_PRICE).asDouble(0.0);
			Double close = doubleOrNull(ohlc, Field.CLOSE);
			Double netChange = doubleOrNull(q, Field.NET_CHANGE);
			Double changePct = (close != null && close > 0.0 && netChange != null)
					? (netChange / close) * 100.0
							: null;

			result.put(compositeKey, Quote.builder()
					.symbol(sym)
					.exchange(canonicalExch)
					.instrumentToken(textOrNull(q.path(Field.INSTRUMENT_TOKEN)))
					.lastTradedPrice(ltp)
					.lastTradedQuantity(longOrNull(q, Field.LAST_QUANTITY))
					.volume(longOrNull(q, Field.VOLUME))
					.averagePrice(doubleOrNull(q, Field.AVERAGE_PRICE))
					.bid(topBid != null ? topBid.price() : null)
					.ask(topAsk != null ? topAsk.price() : null)
					.bidQuantity(topBid != null ? topBid.quantity() : null)
					.askQuantity(topAsk != null ? topAsk.quantity() : null)
					.totalBuyQuantity(longOrNull(q, Field.BUY_QUANTITY))
					.totalSellQuantity(longOrNull(q, Field.SELL_QUANTITY))
					.bids(bids)
					.asks(asks)
					.open(doubleOrNull(ohlc, Field.OPEN))
					.high(doubleOrNull(ohlc, Field.HIGH))
					.low(doubleOrNull(ohlc, Field.LOW))
					.close(close)
					.netChange(netChange)
					.changePercent(changePct)
					.lowerCircuitLimit(doubleOrNull(q, Field.LOWER_CIRCUIT_LIMIT))
					.upperCircuitLimit(doubleOrNull(q, Field.UPPER_CIRCUIT_LIMIT))
					.openInterest(longOrNull(q, Field.OI))
					.oiDayHigh(longOrNull(q, Field.OI_DAY_HIGH))
					.oiDayLow(longOrNull(q, Field.OI_DAY_LOW))
					.lastTradeTime(parseKiteTimestamp(textOrNull(q.path(Field.LAST_TRADE_TIME))))
					.exchangeTimestamp(parseKiteTimestamp(textOrNull(q.path(Field.TIMESTAMP))))
					.build());
		}

		return Collections.unmodifiableMap(result);
	}

	@Override
	public List<Instrument> getInstruments(BrokerCredentials credentials) {
		String csv = executeEndpointRaw(
				EndpointGroup.MARKET_DATA, EndpointAction.INSTRUMENTS_ALL,
				Map.of(), Map.of(), null, null, credentials, null);
		return parseInstrumentsCsv(csv);
	}

	@Override
	public List<Instrument> getInstruments(String exchange, BrokerCredentials credentials) {
		String brokerExch = toBroker(Dictionary.EXCHANGES, exchange);
		String csv = executeEndpointRaw(
				EndpointGroup.MARKET_DATA,
				EndpointAction.INSTRUMENTS_EXCHANGE,
				Map.of(Param.EXCHANGE, brokerExch),
				Map.of(),
				null,
				null,
				credentials,
				null
				);
		return parseInstrumentsCsv(csv);
	}

	@Override
	public BrokerProfile getProfile(BrokerCredentials credentials) {
		JsonNode response = executeEndpoint(EndpointGroup.AUTH, EndpointAction.PROFILE, credentials);
		JsonNode data = response.path(Field.DATA);

		Set<String> exchanges = toCanonicalSet(data.path(Field.EXCHANGES), Dictionary.EXCHANGES);
		Set<String> products = toCanonicalSet(data.path(Field.PRODUCTS), Dictionary.PRODUCTS);
		Set<String> orderTypes = toCanonicalSet(data.path(Field.ORDER_TYPES), Dictionary.ORDER_TYPES);
		Map<String, Object> rawMap = objectMapper.convertValue(data, new TypeReference<Map<String, Object>>() {});

		return BrokerProfile.builder()
				.brokerUserId(textOrNull(data.path(Field.USER_ID)))
				.userName(textOrNull(data.path(Field.USER_NAME)))
				.userShortName(textOrNull(data.path(Field.USER_SHORTNAME)))
				.email(textOrNull(data.path(Field.EMAIL)))
				.userType(textOrNull(data.path(Field.USER_TYPE)))
				.avatarUrl(textOrNull(data.path(Field.AVATAR_URL)))
				.enabledExchanges(exchanges)
				.enabledProducts(products)
				.enabledOrderTypes(orderTypes)
				.mtfEnabled(products.contains(Canonical.PRODUCT_MTF))
				.rawProfile(rawMap)
				.build();
	}

	// ───────────────────────────────────────────────────────────────
	// Zerodha 4xx Error Translation
	// ───────────────────────────────────────────────────────────────

	@Override
	protected BrokerException mapBrokerError(int httpStatusCode, String rawErrorBody, String correlationId) {
		try {
			JsonNode root = objectMapper.readTree(rawErrorBody);
			String errorType = textOrDefault(root.path(Field.ERROR_TYPE), "UnknownError");
			String rawMessage = textOrDefault(root.path(Field.MESSAGE), "Zerodha API returned HTTP " + httpStatusCode);
			ErrorCode canonical = classifyKiteError(errorType, rawMessage, httpStatusCode);
			String userMessage = switch (canonical) {
			case AUTHENTICATION_FAILED -> "Invalid broker credentials. Please verify your API Key and API Secret.";
			case SESSION_EXPIRED -> "Broker session expired or invalid. Please authorize again.";
			default -> rawMessage;
			};

			return BrokerException.builder(canonical, userMessage)
					.brokerCode(ZerodhaConstants.BROKER_CODE)
					.brokerErrorCode(errorType)
					.brokerRawMessage(rawErrorBody)
					.correlationId(correlationId)
					.httpStatusCode(httpStatusCode)
					.build();
		} catch (Exception ex) {
			return BrokerException.builder(ErrorCode.INTERNAL_ERROR, "Failed to parse Zerodha error response")
					.brokerCode(ZerodhaConstants.BROKER_CODE)
					.brokerRawMessage(rawErrorBody)
					.correlationId(correlationId)
					.httpStatusCode(httpStatusCode)
					.cause(ex)
					.build();
		}
	}

	private ErrorCode classifyKiteError(String errorType, String message, int httpStatusCode) {
		if (httpStatusCode == 428) {
			return ErrorCode.CDSL_AUTHORISATION_REQUIRED;
		}
		if (httpStatusCode == 429) {
			return ErrorCode.RATE_LIMIT_EXCEEDED;
		}
		String msgLower = (message == null) ? "" : message.toLowerCase(Locale.ROOT);
		if (msgLower.contains("checksum")) {
			return ErrorCode.AUTHENTICATION_FAILED;
		}
		if (errorType == null) {
			return ErrorCode.INTERNAL_ERROR;
		}

		return switch (errorType) {
		case ErrorType.TOKEN -> ErrorCode.SESSION_EXPIRED;
		case ErrorType.MARGIN -> ErrorCode.INSUFFICIENT_MARGIN;
		case ErrorType.DATA -> ErrorCode.QUOTE_NOT_AVAILABLE;
		case ErrorType.NETWORK -> ErrorCode.BROKER_UNAVAILABLE;
		case ErrorType.PERMISSION -> msgLower.contains("ip")
		? ErrorCode.IP_NOT_WHITELISTED
				: ErrorCode.SEGMENT_NOT_ENABLED;
		case ErrorType.INPUT -> msgLower.contains("quantity")
		? ErrorCode.INVALID_QUANTITY
				: ErrorCode.VALIDATION_ERROR;
		case ErrorType.ORDER -> {
			if (msgLower.contains("freeze")) yield ErrorCode.FREEZE_QUANTITY_EXCEEDED;
			if (msgLower.contains("insufficient") || msgLower.contains("margin")) yield ErrorCode.INSUFFICIENT_MARGIN;
			if (msgLower.contains("otm") || msgLower.contains("out of the money")) yield ErrorCode.OUT_OF_MONEY_BLOCKED;
			if (msgLower.contains("cdsl") || msgLower.contains("edis") || msgLower.contains("tpin")) yield ErrorCode.CDSL_AUTHORISATION_REQUIRED;
			if (msgLower.contains("modify") || msgLower.contains("modification")) yield ErrorCode.MODIFICATION_NOT_ALLOWED;
			if (msgLower.contains("rms")) yield ErrorCode.RMS_BLOCKED;
			yield ErrorCode.ORDER_REJECTED;
		}
		default -> ErrorCode.INTERNAL_ERROR;
		};
	}

	// ───────────────────────────────────────────────────────────────
	// Private Builders & Mappers
	// ───────────────────────────────────────────────────────────────

	private MultiValueMap<String, String> buildOrderFormBody(OrderRequest request, boolean forceAutoSlice) {
		MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
		body.add(Param.EXCHANGE, toBroker(Dictionary.EXCHANGES, request.exchange()));
		body.add(Param.TRADINGSYMBOL, request.symbol().trim());
		body.add(Param.TRANSACTION_TYPE, toBroker(Dictionary.TRANSACTION_TYPES, request.transactionType()));
		body.add(Param.ORDER_TYPE, toBroker(Dictionary.ORDER_TYPES, request.orderType()));
		body.add(Param.QUANTITY, String.valueOf(request.quantity()));
		body.add(Param.PRODUCT, toBroker(Dictionary.PRODUCTS, request.product()));
		body.add(Param.VALIDITY, toBroker(Dictionary.VALIDITIES, request.validity()));

		if (request.price() != null && request.price() > 0.0) {
			body.add(Param.PRICE, String.valueOf(request.price()));
		}
		if (request.triggerPrice() != null && request.triggerPrice() > 0.0) {
			body.add(Param.TRIGGER_PRICE, String.valueOf(request.triggerPrice()));
		}
		if (request.discloseQuantity() != null && request.discloseQuantity() > 0) {
			body.add(Param.DISCLOSED_QUANTITY, String.valueOf(request.discloseQuantity()));
		}
		if (request.marketProtection() != null) {
			body.add(Param.MARKET_PROTECTION, String.valueOf(request.marketProtection()));
		}
		if (request.validityTtl() != null && request.validityTtl() > 0) {
			body.add(Param.VALIDITY_TTL, String.valueOf(request.validityTtl()));
		}
		if (request.tag() != null && !request.tag().isBlank()) {
			body.add(Param.TAG, request.tag().trim());
		}
		if (request.icebergLegs() != null && request.icebergLegs() > 0) {
			body.add(Param.ICEBERG_LEGS, String.valueOf(request.icebergLegs()));
		}
		if (request.icebergQuantity() != null && request.icebergQuantity() > 0) {
			body.add(Param.ICEBERG_QUANTITY, String.valueOf(request.icebergQuantity()));
		}
		if (request.auctionNumber() != null && !request.auctionNumber().isBlank()) {
			body.add(Param.AUCTION_NUMBER, request.auctionNumber().trim());
		}
		if (forceAutoSlice || request.autoslice()) {
			body.add(Param.AUTOSLICE, Boolean.TRUE.toString());
		}
		return body;
	}

	private MultiValueMap<String, String> buildGttFormBody(GttOrderRequest request) {
		if (request.lastPrice() == null || request.lastPrice() <= 0.0) {
			throw BrokerException.builder(
					ErrorCode.VALIDATION_ERROR,
					"Zerodha GTT requires a positive lastPrice reference")
			.brokerCode(ZerodhaConstants.BROKER_CODE)
			.correlationId(request.tag())
			.build();
		}

		String brokerExchange = toBroker(Dictionary.EXCHANGES, request.exchange());
		String brokerGttType = toBroker(Dictionary.GTT_TYPES, request.type());

		List<Double> triggerValues = new ArrayList<>(request.legs().size());
		List<Map<String, Object>> orders = new ArrayList<>(request.legs().size());
		for (GttLeg leg : request.legs()) {
			triggerValues.add(leg.triggerPrice());
			Map<String, Object> orderMap = new LinkedHashMap<>();
			orderMap.put(Param.EXCHANGE, brokerExchange);
			orderMap.put(Param.TRADINGSYMBOL, request.symbol().trim());
			orderMap.put(Param.TRANSACTION_TYPE, toBroker(Dictionary.TRANSACTION_TYPES, leg.transactionType()));
			orderMap.put(Param.QUANTITY, leg.quantity());
			orderMap.put(Param.ORDER_TYPE, toBroker(Dictionary.ORDER_TYPES, leg.orderType()));
			orderMap.put(Param.PRODUCT, toBroker(Dictionary.PRODUCTS, leg.product()));
			orderMap.put(Param.PRICE, leg.price() != null ? leg.price() : 0.0);
			orders.add(orderMap);
		}

		Map<String, Object> condition = new LinkedHashMap<>();
		condition.put(Param.EXCHANGE, brokerExchange);
		condition.put(Param.TRADINGSYMBOL, request.symbol().trim());
		condition.put(Param.TRIGGER_VALUES, triggerValues);
		condition.put(Param.LAST_PRICE, request.lastPrice());

		try {
			MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
			body.add(Param.TYPE, brokerGttType);
			body.add(Param.CONDITION, objectMapper.writeValueAsString(condition));
			body.add(Param.ORDERS, objectMapper.writeValueAsString(orders));
			return body;
		} catch (Exception ex) {
			throw BrokerException.builder(ErrorCode.INTERNAL_ERROR, "Failed to serialize Zerodha GTT payload")
			.brokerCode(ZerodhaConstants.BROKER_CODE)
			.correlationId(request.tag())
			.cause(ex)
			.build();
		}
	}

	private GttOrderResponse mapGttNode(JsonNode node) {
		JsonNode condition = node.path(Param.CONDITION);
		JsonNode triggerValues = condition.path(Param.TRIGGER_VALUES);
		JsonNode orders = node.path(Param.ORDERS);

		List<GttLeg> legs = new ArrayList<>();
		if (orders.isArray()) {
			for (int i = 0; i < orders.size(); i++) {
				JsonNode o = orders.get(i);
				double triggerPrice = (triggerValues.isArray() && i < triggerValues.size())
						? triggerValues.get(i).asDouble(0.0)
								: 0.0;
				legs.add(GttLeg.builder()
						.triggerPrice(triggerPrice)
						.transactionType(toCanonical(Dictionary.TRANSACTION_TYPES, textOrNull(o.path(Param.TRANSACTION_TYPE))))
						.product(toCanonical(Dictionary.PRODUCTS, textOrNull(o.path(Param.PRODUCT))))
						.orderType(toCanonical(Dictionary.ORDER_TYPES, textOrNull(o.path(Param.ORDER_TYPE))))
						.quantity(o.path(Param.QUANTITY).asInt(0))
						.price(doubleOrNull(o, Param.PRICE))
						.build());
			}
		}

		String rawStatus = textOrNull(node.path(Field.STATUS));
		return GttOrderResponse.builder()
				.success(true)
				.triggerId(textOrNull(node.path(Param.ID)))
				.status(rawStatus != null ? rawStatus.toUpperCase(Locale.ROOT) : null)
				.type(toCanonical(Dictionary.GTT_TYPES, textOrNull(node.path(Param.TYPE))))
				.createdAt(parseKiteTimestamp(textOrNull(node.path(Field.CREATED_AT))))
				.updatedAt(parseKiteTimestamp(textOrNull(node.path(Field.UPDATED_AT))))
				.expiresAt(parseKiteTimestamp(textOrNull(node.path(Field.EXPIRES_AT))))
				.legs(List.copyOf(legs))
				.build();
	}

	private List<OrderHistoryItem> mapOrderHistoryList(JsonNode data) {
		if (!data.isArray()) {
			return Collections.emptyList();
		}
		List<OrderHistoryItem> items = new ArrayList<>();
		for (JsonNode node : data) {
			Long orderTs = parseKiteTimestamp(textOrNull(node.path(Field.ORDER_TIMESTAMP)));
			items.add(OrderHistoryItem.builder()
					.orderId(textOrNull(node.path(Field.ORDER_ID)))
					.exchangeOrderId(textOrNull(node.path(Field.EXCHANGE_ORDER_ID)))
					.parentOrderId(textOrNull(node.path(Field.PARENT_ORDER_ID)))
					.symbol(textOrNull(node.path(Param.TRADINGSYMBOL)))
					.exchange(toCanonical(Dictionary.EXCHANGES, textOrNull(node.path(Param.EXCHANGE))))
					.transactionType(toCanonical(Dictionary.TRANSACTION_TYPES, textOrNull(node.path(Param.TRANSACTION_TYPE))))
					.orderType(toCanonical(Dictionary.ORDER_TYPES, textOrNull(node.path(Param.ORDER_TYPE))))
					.product(toCanonical(Dictionary.PRODUCTS, textOrNull(node.path(Param.PRODUCT))))
					.variety(toCanonical(Dictionary.VARIETIES, textOrNull(node.path(Param.VARIETY))))
					.validity(toCanonical(Dictionary.VALIDITIES, textOrNull(node.path(Param.VALIDITY))))
					.quantity(node.path(Param.QUANTITY).asInt(0))
					.filledQuantity(node.path(Field.FILLED_QUANTITY).asInt(0))
					.pendingQuantity(node.path(Field.PENDING_QUANTITY).asInt(0))
					.cancelledQuantity(node.path(Field.CANCELLED_QUANTITY).asInt(0))
					.discloseQuantity(intOrNull(node, Param.DISCLOSED_QUANTITY))
					.price(doubleOrNull(node, Param.PRICE))
					.triggerPrice(doubleOrNull(node, Param.TRIGGER_PRICE))
					.averagePrice(doubleOrNull(node, Field.AVERAGE_PRICE))
					.validityTtl(intOrNull(node, Param.VALIDITY_TTL))
					.status(textOrNull(node.path(Field.STATUS)))
					.statusMessage(textOrNull(node.path(Field.STATUS_MESSAGE)))
					.tag(textOrNull(node.path(Param.TAG)))
					.orderTimestamp(orderTs != null ? orderTs : 0L)
					.exchangeTimestamp(parseKiteTimestamp(textOrNull(node.path(Field.EXCHANGE_TIMESTAMP))))
					.build());
		}
		return List.copyOf(items);
	}

	private List<Trade> mapTradeList(JsonNode data) {
		if (!data.isArray()) {
			return Collections.emptyList();
		}
		List<Trade> trades = new ArrayList<>();
		for (JsonNode node : data) {
			Long orderTs = parseKiteTimestamp(textOrNull(node.path(Field.ORDER_TIMESTAMP)));
			trades.add(Trade.builder()
					.tradeId(textOrNull(node.path(Field.TRADE_ID)))
					.orderId(textOrNull(node.path(Field.ORDER_ID)))
					.exchangeOrderId(textOrNull(node.path(Field.EXCHANGE_ORDER_ID)))
					.symbol(textOrNull(node.path(Param.TRADINGSYMBOL)))
					.exchange(toCanonical(Dictionary.EXCHANGES, textOrNull(node.path(Param.EXCHANGE))))
					.instrumentToken(textOrNull(node.path(Field.INSTRUMENT_TOKEN)))
					.transactionType(toCanonical(Dictionary.TRANSACTION_TYPES, textOrNull(node.path(Param.TRANSACTION_TYPE))))
					.product(toCanonical(Dictionary.PRODUCTS, textOrNull(node.path(Param.PRODUCT))))
					.quantity(node.path(Param.QUANTITY).asInt(0))
					.price(node.path(Field.AVERAGE_PRICE).asDouble(0.0))
					.orderTimestamp(orderTs != null ? orderTs : 0L)
					.exchangeTimestamp(parseKiteTimestamp(textOrNull(node.path(Field.EXCHANGE_TIMESTAMP))))
					.fillTimestamp(parseKiteTimestamp(textOrNull(node.path(Field.FILL_TIMESTAMP))))
					.build());
		}
		return List.copyOf(trades);
	}

	private void addSegmentFundsIfPresent(List<Funds> target, String canonicalSegment, JsonNode segNode, long snapshotTs) {
		if (segNode == null || segNode.isMissingNode() || !segNode.isObject()
				|| !segNode.path(Field.ENABLED).asBoolean(true)) {
			return;
		}
		JsonNode avail = segNode.path(Field.AVAILABLE);
		JsonNode util = segNode.path(Field.UTILISED);

		target.add(Funds.builder()
				.segment(canonicalSegment)
				.availableMargin(segNode.path(Field.NET).asDouble(0.0))
				.availableCash(doubleOrNull(avail, Field.CASH))
				.liveBalance(doubleOrNull(avail, Field.LIVE_BALANCE))
				.openingBalance(doubleOrNull(avail, Field.OPENING_BALANCE))
				.payinAmount(doubleOrNull(avail, Field.INTRADAY_PAYIN))
				.collateralAmount(doubleOrNull(avail, Field.COLLATERAL))
				.adhocMargin(doubleOrNull(avail, Field.ADHOC_MARGIN))
				.totalUtilisedMargin(doubleOrNull(util, Field.DEBITS))
				.payoutAmount(doubleOrNull(util, Field.PAYOUT))
				.spanMargin(doubleOrNull(util, Field.SPAN))
				.exposureMargin(doubleOrNull(util, Field.EXPOSURE))
				.deliveryMargin(doubleOrNull(util, Field.DELIVERY))
				.optionPremium(doubleOrNull(util, Field.OPTION_PREMIUM))
				.holdingSales(doubleOrNull(util, Field.HOLDING_SALES))
				.turnover(doubleOrNull(util, Field.TURNOVER))
				.m2mRealized(doubleOrNull(util, Field.M2M_REALISED))
				.m2mUnrealized(doubleOrNull(util, Field.M2M_UNREALISED))
				.snapshotTimestamp(snapshotTs)
				.build());
	}

	private List<QuoteDepthLevel> mapDepthLevels(JsonNode depthArray) {
		if (!depthArray.isArray() || depthArray.isEmpty()) {
			return Collections.emptyList();
		}
		List<QuoteDepthLevel> levels = new ArrayList<>(depthArray.size());
		for (JsonNode level : depthArray) {
			levels.add(QuoteDepthLevel.builder()
					.price(level.path(Param.PRICE).asDouble(0.0))
					.quantity(level.path(Param.QUANTITY).asInt(0))
					.orderCount(intOrNull(level, Param.ORDERS))
					.build());
		}
		return List.copyOf(levels);
	}

	/**
	 * Parses Zerodha's daily master instruments CSV:
	 * instrument_token,exchange_token,tradingsymbol,name,last_price,expiry,strike,tick_size,lot_size,instrument_type,segment,exchange
	 */
	private List<Instrument> parseInstrumentsCsv(String csv) {
		if (csv == null || csv.isBlank()) {
			return Collections.emptyList();
		}
		String[] lines = csv.split("\\r?\\n");
		List<Instrument> instruments = new ArrayList<>(Math.max(0, lines.length - 1));

		for (int i = 1; i < lines.length; i++) {
			String line = lines[i];
			if (line.isBlank()) {
				continue;
			}
			String[] cols = splitCsvLine(line);
			if (cols.length < 12) {
				continue;
			}

			String instrumentToken = unquote(cols[0]);
			String exchangeToken = unquote(cols[1]);
			String symbol = unquote(cols[2]);
			String rawName = unquote(cols[3]);
			String expiry = blankToNull(unquote(cols[5]));
			Double strike = parseDoubleOrNull(unquote(cols[6]));
			Double tickSize = parseDoubleOrNull(unquote(cols[7]));
			int lotSize = parseIntOrDefault(unquote(cols[8]), 1);
			String instrumentType = unquote(cols[9]).toUpperCase(Locale.ROOT);
			String rawExchange = unquote(cols[11]);
			String canonicalExchange = toCanonical(Dictionary.EXCHANGES, rawExchange);
			String canonicalSegment = config().dictionary().exchangeSegment(canonicalExchange);

			boolean isDerivative = Canonical.INSTRUMENT_FUT.equals(instrumentType)
					|| Canonical.INSTRUMENT_CE.equals(instrumentType)
					|| Canonical.INSTRUMENT_PE.equals(instrumentType);
			String optionType = (Canonical.INSTRUMENT_CE.equals(instrumentType)
					|| Canonical.INSTRUMENT_PE.equals(instrumentType)) ? instrumentType : null;

			instruments.add(Instrument.builder()
					.symbol(symbol)
					.exchange(canonicalExchange)
					.name(isDerivative ? null : blankToNull(rawName))
					.instrumentToken(instrumentToken)
					.exchangeToken(blankToNull(exchangeToken))
					.segment(canonicalSegment != null ? canonicalSegment : unquote(cols[10]))
					.instrumentType(instrumentType)
					.lotSize(lotSize)
					.tickSize(tickSize)
					.multiplier(1.0)
					.underlyingSymbol(isDerivative ? blankToNull(rawName) : null)
					.expiry(expiry)
					.strikePrice(optionType != null ? strike : null)
					.optionType(optionType)
					.build());
		}

		return List.copyOf(instruments);
	}

	private Set<String> toCanonicalSet(JsonNode arrayNode, String dictionaryCategory) {
		if (!arrayNode.isArray()) {
			return Collections.emptySet();
		}
		Set<String> set = new LinkedHashSet<>();
		for (JsonNode item : arrayNode) {
			String val = toCanonical(dictionaryCategory, textOrNull(item));
			if (val != null) {
				set.add(val);
			}
		}
		return Collections.unmodifiableSet(set);
	}

	// ───────────────────────────────────────────────────────────────
	// Low-Level Parsing Utilities
	// ───────────────────────────────────────────────────────────────

	private static long nextSixAmIstEpochMillis() {
		ZonedDateTime now = ZonedDateTime.now(ZerodhaConstants.IST_ZONE);
		ZonedDateTime sixAm = now.withHour(ZerodhaConstants.DAILY_TOKEN_EXPIRY_HOUR_IST)
				.withMinute(0).withSecond(0).withNano(0);
		if (!now.isBefore(sixAm)) {
			sixAm = sixAm.plusDays(1);
		}
		return sixAm.toInstant().toEpochMilli();
	}

	private static Long parseKiteTimestamp(String ts) {
		if (ts == null || ts.isBlank()) {
			return null;
		}
		try {
			LocalDateTime ldt = LocalDateTime.parse(ts.trim(), ZerodhaConstants.KITE_TIMESTAMP_FORMAT);
			return ldt.atZone(ZerodhaConstants.IST_ZONE).toInstant().toEpochMilli();
		} catch (Exception ex) {
			return null;
		}
	}

	private static String textOrNull(JsonNode node) {
		if (node == null || node.isMissingNode() || node.isNull()) {
			return null;
		}
		String value = node.asString("");
		return value.isBlank() ? null : value;
	}

	private static String textOrDefault(JsonNode node, String fallback) {
		String val = textOrNull(node);
		return val != null ? val : fallback;
	}

	private static Double doubleOrNull(JsonNode parent, String field) {
		JsonNode node = parent.path(field);
		return (node.isMissingNode() || node.isNull()) ? null : node.asDouble();
	}

	private static Integer intOrNull(JsonNode parent, String field) {
		JsonNode node = parent.path(field);
		return (node.isMissingNode() || node.isNull()) ? null : node.asInt();
	}

	private static Long longOrNull(JsonNode parent, String field) {
		JsonNode node = parent.path(field);
		return (node.isMissingNode() || node.isNull()) ? null : node.asLong();
	}

	private static Boolean boolOrNull(JsonNode parent, String field) {
		JsonNode node = parent.path(field);
		return (node.isMissingNode() || node.isNull()) ? null : node.asBoolean();
	}

	private static String[] splitCsvLine(String line) {
		List<String> fields = new ArrayList<>(12);
		StringBuilder current = new StringBuilder(32);
		boolean inQuotes = false;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (c == '"') {
				inQuotes = !inQuotes;
			} else if (c == ',' && !inQuotes) {
				fields.add(current.toString());
				current.setLength(0);
			} else {
				current.append(c);
			}
		}
		fields.add(current.toString());
		return fields.toArray(String[]::new);
	}

	private static String unquote(String s) {
		String trimmed = s.trim();
		if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
			return trimmed.substring(1, trimmed.length() - 1);
		}
		return trimmed;
	}

	private static String blankToNull(String s) {
		return (s == null || s.isBlank()) ? null : s;
	}

	private static Double parseDoubleOrNull(String s) {
		if (s == null || s.isBlank()) {
			return null;
		}
		try {
			return Double.parseDouble(s);
		} catch (NumberFormatException ex) {
			return null;
		}
	}

	private static int parseIntOrDefault(String s, int fallback) {
		if (s == null || s.isBlank()) {
			return fallback;
		}
		try {
			return Integer.parseInt(s);
		} catch (NumberFormatException ex) {
			return fallback;
		}
	}
}