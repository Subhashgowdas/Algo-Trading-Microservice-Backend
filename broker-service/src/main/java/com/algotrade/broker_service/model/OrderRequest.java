package com.algotrade.broker_service.model;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

@Builder
@Jacksonized
public record OrderRequest(

		@NotBlank(message = "Symbol is required")
		String symbol,                // e.g., "RELIANCE" or "NIFTY24MAY22000CE"

		@NotBlank(message = "Exchange is required")
		String exchange,              // Canonical: "NSE", "BSE", "NFO", "MCX"

		@NotBlank(message = "Order Type is required")
		String orderType,             // Canonical: MARKET, LIMIT, SL, SL_M

		@NotBlank(message = "Transaction Type is required")
		String transactionType,       // BUY or SELL

		@NotBlank(message = "Variety is required")
		String variety,               // Canonical: REGULAR, AMO, CO, ICEBERG, AUCTION

		@Min(value = 1, message = "Quantity must be at least 1")
		int quantity,                 // Order quantity (shares or lots)

		Double price,                 // Limit price. Null for MARKET/SL_M

		Double triggerPrice,          // Trigger price for SL, SL_M, CO. Null otherwise

		@NotBlank(message = "Product is required")
		String product,               // Canonical: CNC, MIS, NRML, MTF

		@NotBlank(message = "Validity is required")
		String validity,              // Canonical: DAY, IOC, TTL

		@Min(value = 1, message = "Validity TTL must be at least 1 minute")
		Integer validityTtl,          // Lifetime in mins for TTL validity. Null for DAY/IOC

		@Min(value = 1, message = "Disclosed quantity must be at least 1")
		Integer discloseQuantity,     // Quantity to disclose publicly. Null if omitted

		Integer marketProtection,     // % for MARKET/SL_M orders (-1 for auto). Null if omitted

		@Size(max = 20, message = "Tag must not exceed 20 characters")
		@Pattern(regexp = "^[a-zA-Z0-9]*$", message = "Tag must be alphanumeric")
		String tag,                   // Optional caller/strategy reference

		Double targetPrice,           // Target price for bracket orders. Null if omitted

		Double stopLossPrice,         // Stop-loss price for bracket/cover orders. Null if omitted

		Double trailingStoploss,      // Trailing stop-loss for cover orders. Null if omitted

		Integer icebergLegs,          // Number of legs (2-50) for ICEBERG. Null if omitted

		@Min(value = 1, message = "Iceberg quantity must be at least 1")
		Integer icebergQuantity,      // Split quantity per leg for ICEBERG. Null if omitted

		String auctionNumber,         // Required only for AUCTION variety. Null if omitted

		boolean autoslice             // True to auto-split orders exceeding exchange freeze limits

		) {}
