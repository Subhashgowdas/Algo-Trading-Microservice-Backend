package com.algotrade.broker_service.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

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
import com.algotrade.broker_service.service.BrokerService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

/**
 * Production REST controller exposing all canonical {@link BrokerService} operations
 * under {@code /api/broker/{brokerName}}.
 *
 * Design notes:
 *  - Depends strictly on the {@link BrokerService} port interface.
 *  - Enforces Bean Validation ({@code @Valid} / {@code @Validated}) at the HTTP boundary;
 *    errors are translated into structured JSON by {@code BrokerExceptionHandler}.
 *  - Avoids request bodies on HTTP {@code DELETE} endpoints for full proxy/API-gateway compatibility.
 */
@RestController
@Validated
@RequestMapping("/api/broker/{brokerName}")
public class BrokerController {

	private final BrokerService brokerService;

	public BrokerController(BrokerService brokerService) {
		this.brokerService = brokerService;
	}

	// ───────────────────────────────────────────────────────────────
	// Session & Account Profile
	// ───────────────────────────────────────────────────────────────

	@GetMapping("/profile")
	public ResponseEntity<BrokerProfile> getProfile(@PathVariable @NotBlank String brokerName) {
		return ResponseEntity.ok(brokerService.getProfile(brokerName));
	}

	@DeleteMapping("/session")
	public ResponseEntity<Void> logout(@PathVariable @NotBlank String brokerName) {
		brokerService.logout(brokerName);
		return ResponseEntity.noContent().build();
	}

	// ───────────────────────────────────────────────────────────────
	// Core Order Operations
	// ───────────────────────────────────────────────────────────────

	@PostMapping("/orders")
	public ResponseEntity<OrderResponse> placeOrder(
			@PathVariable @NotBlank String brokerName,
			@Valid @RequestBody OrderRequest request) {
		return ResponseEntity.ok(brokerService.placeOrder(brokerName, request));
	}

	@PostMapping("/orders/auto-slice")
	public ResponseEntity<List<OrderResponse>> placeAutoSliceOrder(
			@PathVariable @NotBlank String brokerName,
			@Valid @RequestBody OrderRequest request) {
		return ResponseEntity.ok(brokerService.placeAutoSliceOrder(brokerName, request));
	}

	@PutMapping("/orders/{orderId}")
	public ResponseEntity<OrderResponse> modifyOrder(
			@PathVariable @NotBlank String brokerName,
			@PathVariable @NotBlank String orderId,
			@Valid @RequestBody ModifyOrderRequest request) {

		ModifyOrderRequest normalized = ModifyOrderRequest.builder()
				.orderId(orderId)
				.variety(request.variety())
				.quantity(request.quantity())
				.price(request.price())
				.triggerPrice(request.triggerPrice())
				.orderType(request.orderType())
				.validity(request.validity())
				.discloseQuantity(request.discloseQuantity())
				.build();

		return ResponseEntity.ok(brokerService.modifyOrder(brokerName, normalized));
	}

	@DeleteMapping("/orders/{orderId}")
	public ResponseEntity<OrderResponse> cancelOrder(
			@PathVariable @NotBlank String brokerName,
			@PathVariable @NotBlank String orderId,
			@RequestParam(defaultValue = "REGULAR") @NotBlank String variety,
			@RequestParam(required = false) String parentOrderId) {

		CancelOrderRequest request = CancelOrderRequest.builder()
				.orderId(orderId)
				.variety(variety)
				.parentOrderId(parentOrderId)
				.build();

		return ResponseEntity.ok(brokerService.cancelOrder(brokerName, request));
	}

	// ───────────────────────────────────────────────────────────────
	// Order Book, Lifecycle History & Executed Trades
	// ───────────────────────────────────────────────────────────────

	@GetMapping("/orders")
	public ResponseEntity<List<OrderHistoryItem>> getOrders(@PathVariable @NotBlank String brokerName) {
		return ResponseEntity.ok(brokerService.getOrders(brokerName));
	}

	@GetMapping("/orders/{orderId}/history")
	public ResponseEntity<List<OrderHistoryItem>> getOrderHistory(
			@PathVariable @NotBlank String brokerName,
			@PathVariable @NotBlank String orderId) {
		return ResponseEntity.ok(brokerService.getOrderHistory(brokerName, orderId));
	}

	@GetMapping("/trades")
	public ResponseEntity<List<Trade>> getTrades(@PathVariable @NotBlank String brokerName) {
		return ResponseEntity.ok(brokerService.getTrades(brokerName));
	}

	@GetMapping("/orders/{orderId}/trades")
	public ResponseEntity<List<Trade>> getOrderTrades(
			@PathVariable @NotBlank String brokerName,
			@PathVariable @NotBlank String orderId) {
		return ResponseEntity.ok(brokerService.getOrderTrades(brokerName, orderId));
	}

	// ───────────────────────────────────────────────────────────────
	// GTT Operations
	// ───────────────────────────────────────────────────────────────

	@PostMapping("/gtt")
	public ResponseEntity<GttOrderResponse> placeGttOrder(
			@PathVariable @NotBlank String brokerName,
			@Valid @RequestBody GttOrderRequest request) {
		return ResponseEntity.ok(brokerService.placeGttOrder(brokerName, request));
	}

	@PutMapping("/gtt/{gttId}")
	public ResponseEntity<GttOrderResponse> modifyGttOrder(
			@PathVariable @NotBlank String brokerName,
			@PathVariable @NotBlank String gttId,
			@Valid @RequestBody GttOrderRequest request) {

		GttOrderModifyRequest modifyRequest = GttOrderModifyRequest.builder()
				.gttId(gttId)
				.request(request)
				.build();

		return ResponseEntity.ok(brokerService.modifyGttOrder(brokerName, modifyRequest));
	}

	@DeleteMapping("/gtt/{gttId}")
	public ResponseEntity<GttOrderResponse> cancelGttOrder(
			@PathVariable @NotBlank String brokerName,
			@PathVariable @NotBlank String gttId) {

		GttCancelRequest cancelRequest = GttCancelRequest.builder()
				.gttId(gttId)
				.build();

		return ResponseEntity.ok(brokerService.cancelGttOrder(brokerName, cancelRequest));
	}

	@GetMapping("/gtt")
	public ResponseEntity<List<GttOrderResponse>> getGttOrders(@PathVariable @NotBlank String brokerName) {
		return ResponseEntity.ok(brokerService.getGttOrders(brokerName));
	}

	@GetMapping("/gtt/{gttId}")
	public ResponseEntity<GttOrderResponse> getGttOrder(
			@PathVariable @NotBlank String brokerName,
			@PathVariable @NotBlank String gttId) {
		return ResponseEntity.ok(brokerService.getGttOrder(brokerName, gttId));
	}

	// ───────────────────────────────────────────────────────────────
	// Portfolio: Positions, Holdings & Funds
	// ───────────────────────────────────────────────────────────────

	@GetMapping("/positions")
	public ResponseEntity<List<Position>> getPositions(@PathVariable @NotBlank String brokerName) {
		return ResponseEntity.ok(brokerService.getPositions(brokerName));
	}

	@PutMapping("/positions/convert")
	public ResponseEntity<Map<String, Boolean>> convertPosition(
			@PathVariable @NotBlank String brokerName,
			@Valid @RequestBody ConvertPositionRequest request) {
		boolean converted = brokerService.convertPosition(brokerName, request);
		return ResponseEntity.ok(Map.of("converted", converted));
	}

	@GetMapping("/holdings")
	public ResponseEntity<List<Holding>> getHoldings(@PathVariable @NotBlank String brokerName) {
		return ResponseEntity.ok(brokerService.getHoldings(brokerName));
	}

	@GetMapping("/funds")
	public ResponseEntity<List<Funds>> getFunds(@PathVariable @NotBlank String brokerName) {
		return ResponseEntity.ok(brokerService.getFunds(brokerName));
	}

	// ───────────────────────────────────────────────────────────────
	// Market Data & Instruments
	// ───────────────────────────────────────────────────────────────

	@GetMapping("/quotes")
	public ResponseEntity<Quote> getQuote(
			@PathVariable @NotBlank String brokerName,
			@RequestParam @NotBlank String exchange,
			@RequestParam @NotBlank String symbol) {
		return ResponseEntity.ok(brokerService.getQuote(brokerName, exchange, symbol));
	}

	@GetMapping("/quotes/batch")
	public ResponseEntity<Map<String, Quote>> getQuotes(
			@PathVariable @NotBlank String brokerName,
			@RequestParam @NotEmpty List<String> instruments) {
		return ResponseEntity.ok(brokerService.getQuotes(brokerName, instruments));
	}

	@GetMapping("/instruments")
	public ResponseEntity<List<Instrument>> getInstruments(
			@PathVariable @NotBlank String brokerName,
			@RequestParam(required = false) String exchange) {
		if (exchange != null && !exchange.isBlank()) {
			return ResponseEntity.ok(brokerService.getInstruments(brokerName, exchange));
		}
		return ResponseEntity.ok(brokerService.getInstruments(brokerName));
	}
}