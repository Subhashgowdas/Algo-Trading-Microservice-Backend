package com.algotrade.broker_service.brokerAdapter.core;

import java.util.Locale;
import java.util.Set;

import com.algotrade.broker_service.brokerAdapter.core.CompiledBrokerConfig.Capabilities;
import com.algotrade.broker_service.brokerAdapter.core.CompiledBrokerConfig.FieldRules;
import com.algotrade.broker_service.brokerAdapter.core.CompiledBrokerConfig.GttTypeRule;
import com.algotrade.broker_service.brokerAdapter.core.CompiledBrokerConfig.IcebergCapability;
import com.algotrade.broker_service.brokerAdapter.core.CompiledBrokerConfig.MarketProtectionCapability;
import com.algotrade.broker_service.brokerAdapter.core.CompiledBrokerConfig.OrderTypeRule;
import com.algotrade.broker_service.brokerAdapter.core.CompiledBrokerConfig.ProductRule;
import com.algotrade.broker_service.brokerAdapter.core.CompiledBrokerConfig.ValidityRule;
import com.algotrade.broker_service.brokerAdapter.core.CompiledBrokerConfig.VarietyRule;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.broker_service.model.CancelOrderRequest;
import com.algotrade.broker_service.model.ConvertPositionRequest;
import com.algotrade.broker_service.model.GttLeg;
import com.algotrade.broker_service.model.GttOrderRequest;
import com.algotrade.broker_service.model.ModifyOrderRequest;
import com.algotrade.broker_service.model.OrderRequest;

/**
 * Stateless, sub-millisecond pre-trade validator driven 100% by {@link CompiledBrokerConfig}.
 *
 * Zero hardcoded exchanges, segments, transaction types, position types, or GTT leg counts:
 * every rule is resolved in O(1) from the broker's compiled PostgreSQL metadata.
 */
public final class OrderRuleValidator {

	private OrderRuleValidator() {}

	public static void validateOrder(OrderRequest request, CompiledBrokerConfig config) {
		String broker = config.brokerCode();
		if (request == null) {
			throw validationError(broker, "OrderRequest must not be null");
		}
		if (request.quantity() < 1) {
			throw BrokerException.builder(ErrorCode.INVALID_QUANTITY, "Order quantity must be at least 1")
			.brokerCode(broker)
			.correlationId(request.tag())
			.build();
		}

		String exchange = upper(request.exchange());
		String orderType = upper(request.orderType());
		String variety = upper(request.variety());
		String product = upper(request.product());
		String validity = upper(request.validity());
		String txnType = upper(request.transactionType());

		// 1. Dictionary membership validation (all dynamic from broker_metadata.dictionary)
		config.dictionary().toBroker("exchanges", exchange, broker);
		config.dictionary().toBroker("orderTypes", orderType, broker);
		config.dictionary().toBroker("varieties", variety, broker);
		config.dictionary().toBroker("products", product, broker);
		config.dictionary().toBroker("validities", validity, broker);
		config.dictionary().toBroker("transactionTypes", txnType, broker);

		// 2. Capability checks
		Capabilities caps = config.capabilities();
		if ("AMO".equals(variety) && !caps.amoSupport()) {
			throw unsupported(broker, "AMO orders");
		}
		if ("CO".equals(variety) && !caps.coSupport()) {
			throw unsupported(broker, "Cover Orders (CO)");
		}
		if ("AUCTION".equals(variety) && !caps.auctionSupport()) {
			throw unsupported(broker, "Auction orders");
		}
		if ("ICEBERG".equals(variety) && caps.iceberg() == null) {
			throw unsupported(broker, "Iceberg orders");
		}
		if (request.autoslice() && !caps.autoSlice().supported()) {
			throw unsupported(broker, "Auto-slice orders");
		}
		if ("MTF".equals(product) && !caps.mtfAllowedExchanges().isEmpty()
				&& !caps.mtfAllowedExchanges().contains(exchange)) {
			throw BrokerException.builder(
					ErrorCode.INVALID_PRODUCT,
					"MTF is not allowed on exchange " + exchange + " for broker " + broker)
			.brokerCode(broker)
			.correlationId(request.tag())
			.build();
		}

		FieldRules rules = config.fieldRules();

		// 3. OrderType price & trigger rules
		OrderTypeRule otRule = rules.orderTypes().get(orderType);
		if (otRule != null) {
			if (otRule.requiresPrice() && (request.price() == null || request.price() <= 0.0)) {
				throw validationError(broker, orderType + " order requires a positive limit price", request.tag());
			}
			if (otRule.priceMustBeZero() && request.price() != null && request.price() > 0.0) {
				throw validationError(broker, orderType + " order must not specify a non-zero limit price", request.tag());
			}
			if (otRule.requiresTriggerPrice() && (request.triggerPrice() == null || request.triggerPrice() <= 0.0)) {
				throw validationError(broker, orderType + " order requires a positive triggerPrice", request.tag());
			}
			if (request.marketProtection() != null) {
				if (!otRule.supportsMarketProtection()) {
					throw validationError(broker, "marketProtection is not supported for " + orderType + " orders", request.tag());
				}
				validateMarketProtection(request.marketProtection(), caps.marketProtection(), broker, request.tag());
			}
		}

		// 4. Variety rules (required fields + allowed products)
		VarietyRule varietyRule = rules.varieties().get(variety);
		if (varietyRule != null) {
			if (!varietyRule.allowedProducts().isEmpty() && !varietyRule.allowedProducts().contains(product)) {
				throw BrokerException.builder(
						ErrorCode.INVALID_PRODUCT,
						"Product " + product + " is not allowed for variety " + variety + " on " + broker)
				.brokerCode(broker)
				.correlationId(request.tag())
				.build();
			}
			validateRequiredVarietyFields(varietyRule.requiredFields(), request, broker);
		}
		if ("ICEBERG".equals(variety) && caps.iceberg() != null) {
			validateIcebergBounds(request, caps.iceberg(), broker);
		}

		// 5. Product segment & transactionType rules (resolved dynamically via dictionary.exchangeSegments)
		ProductRule productRule = rules.products().get(product);
		if (productRule != null) {
			String segment = config.dictionary().exchangeSegment(exchange);
			if (segment != null && !productRule.allowedSegments().isEmpty()
					&& !productRule.allowedSegments().contains(segment)) {
				throw BrokerException.builder(
						ErrorCode.INVALID_PRODUCT,
						"Product " + product + " is not allowed in segment " + segment + " (exchange " + exchange + ")")
				.brokerCode(broker)
				.correlationId(request.tag())
				.build();
			}
			if (!productRule.allowedTransactionTypes().isEmpty()
					&& !productRule.allowedTransactionTypes().contains(txnType)) {
				throw validationError(broker,
						"Transaction type " + txnType + " is not allowed for product " + product, request.tag());
			}
		}

		// 6. Validity rules (TTL)
		ValidityRule validityRule = rules.validities().get(validity);
		if (validityRule != null && validityRule.requiresValidityTtl()
				&& (request.validityTtl() == null || request.validityTtl() < 1)) {
			throw validationError(broker, "validityTtl (>= 1 minute) is required when validity is TTL", request.tag());
		}

		// 7. Disclosed quantity sanity check
		if (request.discloseQuantity() != null && request.discloseQuantity() > request.quantity()) {
			throw BrokerException.builder(
					ErrorCode.INVALID_QUANTITY,
					"discloseQuantity cannot exceed total order quantity")
			.brokerCode(broker)
			.correlationId(request.tag())
			.build();
		}
	}

	public static void validateModifyOrder(ModifyOrderRequest request, CompiledBrokerConfig config) {
		String broker = config.brokerCode();
		if (request == null) {
			throw validationError(broker, "ModifyOrderRequest must not be null");
		}
		if (request.orderId() == null || request.orderId().isBlank()) {
			throw validationError(broker, "orderId is required for order modification");
		}
		config.dictionary().toBroker("varieties", upper(request.variety()), broker);

		if (request.orderType() != null && !request.orderType().isBlank()) {
			config.dictionary().toBroker("orderTypes", upper(request.orderType()), broker);
		}
		if (request.validity() != null && !request.validity().isBlank()) {
			config.dictionary().toBroker("validities", upper(request.validity()), broker);
		}
		if (request.quantity() != null && request.quantity() < 1) {
			throw BrokerException.builder(ErrorCode.INVALID_QUANTITY, "Modified quantity must be at least 1")
			.brokerCode(broker)
			.build();
		}
		if (request.discloseQuantity() != null && request.quantity() != null
				&& request.discloseQuantity() > request.quantity()) {
			throw BrokerException.builder(
					ErrorCode.INVALID_QUANTITY,
					"discloseQuantity cannot exceed modified order quantity")
			.brokerCode(broker)
			.build();
		}
		if (request.price() != null && request.price() < 0.0) {
			throw validationError(broker, "Modified price cannot be negative");
		}
		if (request.triggerPrice() != null && request.triggerPrice() < 0.0) {
			throw validationError(broker, "Modified triggerPrice cannot be negative");
		}
	}

	public static void validateCancelOrder(CancelOrderRequest request, CompiledBrokerConfig config) {
		String broker = config.brokerCode();
		if (request == null) {
			throw validationError(broker, "CancelOrderRequest must not be null");
		}
		if (request.orderId() == null || request.orderId().isBlank()) {
			throw validationError(broker, "orderId is required for cancellation");
		}
		config.dictionary().toBroker("varieties", upper(request.variety()), broker);
	}

	public static void validateConvertPosition(ConvertPositionRequest request, CompiledBrokerConfig config) {
		String broker = config.brokerCode();
		if (request == null) {
			throw validationError(broker, "ConvertPositionRequest must not be null");
		}
		if (request.quantity() < 1) {
			throw BrokerException.builder(ErrorCode.INVALID_QUANTITY, "Conversion quantity must be at least 1")
			.brokerCode(broker)
			.build();
		}
		config.dictionary().toBroker("exchanges", upper(request.exchange()), broker);
		String oldProd = upper(request.oldProduct());
		String newProd = upper(request.newProduct());
		config.dictionary().toBroker("products", oldProd, broker);
		config.dictionary().toBroker("products", newProd, broker);
		if (oldProd.equals(newProd)) {
			throw validationError(broker, "oldProduct and newProduct must be different for position conversion");
		}
		config.dictionary().toBroker("transactionTypes", upper(request.transactionType()), broker);
		config.dictionary().toBroker("positionTypes", upper(request.positionType()), broker);
	}

	public static void validateGttOrder(GttOrderRequest request, CompiledBrokerConfig config) {
		String broker = config.brokerCode();
		if (!config.capabilities().gttSupport()) {
			throw unsupported(broker, "GTT orders");
		}
		if (request == null) {
			throw validationError(broker, "GttOrderRequest must not be null");
		}

		String type = upper(request.type());
		config.dictionary().toBroker("gttTypes", type, broker);
		config.dictionary().toBroker("exchanges", upper(request.exchange()), broker);

		int legCount = (request.legs() == null) ? 0 : request.legs().size();
		if (legCount == 0) {
			throw validationError(broker, "At least one GTT leg is required", request.tag());
		}

		GttTypeRule gttRule = config.fieldRules().gttTypes().get(type);
		if (gttRule != null && legCount != gttRule.legCount()) {
			throw validationError(broker,
					type + " GTT requires exactly " + gttRule.legCount() + " leg(s), got " + legCount,
					request.tag());
		}

		for (int i = 0; i < legCount; i++) {
			GttLeg leg = request.legs().get(i);
			if (leg.triggerPrice() <= 0.0) {
				throw validationError(broker, "GTT leg[" + i + "] triggerPrice must be positive", request.tag());
			}
			if (leg.quantity() < 1) {
				throw BrokerException.builder(ErrorCode.INVALID_QUANTITY, "GTT leg[" + i + "] quantity must be at least 1")
				.brokerCode(broker)
				.correlationId(request.tag())
				.build();
			}
			String legOrderType = upper(leg.orderType());
			config.dictionary().toBroker("transactionTypes", upper(leg.transactionType()), broker);
			config.dictionary().toBroker("products", upper(leg.product()), broker);
			config.dictionary().toBroker("orderTypes", legOrderType, broker);

			OrderTypeRule legOtRule = config.fieldRules().orderTypes().get(legOrderType);
			if (legOtRule != null && legOtRule.requiresPrice() && (leg.price() == null || leg.price() <= 0.0)) {
				throw validationError(broker, "GTT leg[" + i + "] " + legOrderType + " order requires a positive price", request.tag());
			}
		}
	}

	// ───────────────────────────────────────────────────────────────
	// Private Helpers
	// ───────────────────────────────────────────────────────────────

	private static void validateMarketProtection(
			int value,
			MarketProtectionCapability cap,
			String broker,
			String tag) {
		if (cap == null) {
			return;
		}
		boolean valid = (value == cap.autoValue())
				|| (value >= cap.minCustomValue() && value <= cap.maxCustomValue());
		if (!valid) {
			throw validationError(broker,
					"marketProtection must be " + cap.autoValue() + " (auto) or between "
							+ cap.minCustomValue() + " and " + cap.maxCustomValue(),
							tag);
		}
	}

	private static void validateRequiredVarietyFields(Set<String> requiredFields, OrderRequest req, String broker) {
		for (String field : requiredFields) {
			boolean missing = switch (field) {
			case "triggerPrice" -> req.triggerPrice() == null || req.triggerPrice() <= 0.0;
			case "icebergLegs" -> req.icebergLegs() == null || req.icebergLegs() < 1;
			case "icebergQuantity" -> req.icebergQuantity() == null || req.icebergQuantity() < 1;
			case "auctionNumber" -> req.auctionNumber() == null || req.auctionNumber().isBlank();
			default -> false;
			};
			if (missing) {
				throw validationError(broker,
						"Field '" + field + "' is required for variety " + req.variety(), req.tag());
			}
		}
	}

	private static void validateIcebergBounds(OrderRequest req, IcebergCapability cap, String broker) {
		if (req.icebergLegs() != null
				&& (req.icebergLegs() < cap.minLegs() || req.icebergLegs() > cap.maxLegs())) {
			throw validationError(broker,
					"icebergLegs must be between " + cap.minLegs() + " and " + cap.maxLegs(), req.tag());
		}
		if (req.icebergQuantity() != null && req.icebergQuantity() > req.quantity()) {
			throw BrokerException.builder(
					ErrorCode.INVALID_QUANTITY,
					"icebergQuantity cannot exceed total order quantity")
			.brokerCode(broker)
			.correlationId(req.tag())
			.build();
		}
	}

	private static String upper(String value) {
		return (value == null) ? "" : value.trim().toUpperCase(Locale.ROOT);
	}

	private static BrokerException validationError(String broker, String message) {
		return validationError(broker, message, null);
	}

	private static BrokerException validationError(String broker, String message, String tag) {
		return BrokerException.builder(ErrorCode.VALIDATION_ERROR, message)
				.brokerCode(broker)
				.correlationId(tag)
				.build();
	}

	private static BrokerException unsupported(String broker, String feature) {
		return BrokerException.builder(
				ErrorCode.UNSUPPORTED_OPERATION,
				broker + " does not support " + feature)
				.brokerCode(broker)
				.build();
	}
}