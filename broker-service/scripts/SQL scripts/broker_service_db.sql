CREATE DATABASE algotrade_broker_db
    WITH 
    ENCODING = 'UTF8'
    LC_COLLATE = 'en_US.UTF-8'
    LC_CTYPE = 'en_US.UTF-8'
    TEMPLATE = template0;

------------------------------------

CREATE TABLE algotrade_broker_db.public.broker_metadata (
    broker_id       BIGSERIAL PRIMARY KEY,
    broker_code     VARCHAR(50) UNIQUE NOT NULL,
    display_name    VARCHAR(100) NOT NULL,

    base_url        VARCHAR(255) NOT NULL,
    auth_url        VARCHAR(255) NOT NULL,

    endpoints       JSONB NOT NULL,
    capabilities    JSONB NOT NULL,
    dictionary      JSONB NOT NULL,
    field_rules     JSONB NOT NULL,
    rate_limits     JSONB NOT NULL,

    -- Columns managed by BaseEntity
    status          VARCHAR(20) NOT NULL DEFAULT 'ACTV',
    created_at      TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,

    -- Enforce uppercase broker_code to prevent lookup mismatches
    CONSTRAINT chk_broker_code_upper
        CHECK (broker_code = UPPER(broker_code))
);

-- Supports startup warm-up: findByStatus('ACTV')
CREATE INDEX idx_broker_metadata_status      ON broker_metadata(status);
-- Supports cache-miss lookup: findByBrokerCodeAndStatus(code, 'ACTV')
CREATE INDEX idx_broker_metadata_code_status ON broker_metadata(broker_code, status);


-- =====================================================================
-- Seed Data: ZERODHA (Kite Connect v3)
-- =====================================================================

INSERT INTO algotrade_broker_db.public.broker_metadata (
    broker_code,
    display_name,
    status,
    base_url,
    auth_url,
    endpoints,
    capabilities,
    dictionary,
    field_rules,
    rate_limits
) VALUES (
    'ZERODHA',
    'Zerodha Kite Connect v3',
    'ACTV',
    'https://api.kite.trade',
    'https://kite.zerodha.com/connect/login',

    -- ENDPOINTS (omitted rateBucket defaults to GENERAL; omitted pool defaults to HOT)
    $json$
    {
        "auth": {
            "token_exchange":  { "method": "POST",   "path": "/session/token" },
            "logout":          { "method": "DELETE", "path": "/session/token" },
            "profile":         { "method": "GET",    "path": "/user/profile" },
            "margins_all":     { "method": "GET",    "path": "/user/margins" },
            "margins_segment": { "method": "GET",    "path": "/user/margins/{segment}" }
        },
        "orders": {
            "place":           { "method": "POST",   "path": "/orders/{variety}",             "rateBucket": "ORDER" },
            "modify":          { "method": "PUT",    "path": "/orders/{variety}/{order_id}",  "rateBucket": "ORDER" },
            "cancel":          { "method": "DELETE", "path": "/orders/{variety}/{order_id}",  "rateBucket": "ORDER" },
            "order_book":      { "method": "GET",    "path": "/orders" },
            "history":         { "method": "GET",    "path": "/orders/{order_id}" },
            "trades_all":      { "method": "GET",    "path": "/trades" },
            "trades_by_order": { "method": "GET",    "path": "/orders/{order_id}/trades" }
        },
        "portfolio": {
            "holdings":         { "method": "GET", "path": "/portfolio/holdings" },
            "positions":        { "method": "GET", "path": "/portfolio/positions" },
            "convert_position": { "method": "PUT", "path": "/portfolio/positions" }
        },
        "gtt": {
            "place":      { "method": "POST",   "path": "/gtt/triggers",      "rateBucket": "ORDER" },
            "list":       { "method": "GET",    "path": "/gtt/triggers" },
            "get_single": { "method": "GET",    "path": "/gtt/triggers/{id}" },
            "modify":     { "method": "PUT",    "path": "/gtt/triggers/{id}", "rateBucket": "ORDER" },
            "delete":     { "method": "DELETE", "path": "/gtt/triggers/{id}", "rateBucket": "ORDER" }
        },
        "market_data": {
            "quote":                { "method": "GET", "path": "/quote",                                            "rateBucket": "QUOTE" },
            "ohlc":                 { "method": "GET", "path": "/quote/ohlc",                                       "rateBucket": "QUOTE" },
            "ltp":                  { "method": "GET", "path": "/quote/ltp",                                        "rateBucket": "QUOTE" },
            "instruments_all":      { "method": "GET", "path": "/instruments",                                      "pool": "BULK" },
            "instruments_exchange": { "method": "GET", "path": "/instruments/{exchange}",                           "pool": "BULK" },
            "historical":           { "method": "GET", "path": "/instruments/historical/{instrument_token}/{interval}", "rateBucket": "HISTORICAL", "pool": "BULK" }
        }
    }
    $json$::jsonb,

    -- CAPABILITIES
    $json$
    {
        "iceberg": {
            "minLegs": 2,
            "maxLegs": 50,
            "minOrderValueEquity": 100000
        },
        "marketProtection": {
            "autoValue": -1,
            "minCustomValue": 1,
            "maxCustomValue": 100,
            "defaultPercentage": 2.0
        },
        "autoSlice": {
            "supported": true,
            "maxSlices": 10
        },
        "mtf": {
            "allowedExchanges": ["NSE", "BSE"]
        },
        "marketDataLimits": {
            "maxQuoteInstruments": 500,
            "maxOhlcInstruments": 1000,
            "maxLtpInstruments": 1000
        },
        "auctionSupport": true,
        "gttSupport": true,
        "amoSupport": true,
        "coSupport": true
    }
    $json$::jsonb,

    -- DICTIONARY (Canonical -> Zerodha Kite v3)
    $json$
    {
        "exchanges": {
            "NSE": "NSE",
            "BSE": "BSE",
            "NFO": "NFO",
            "BFO": "BFO",
            "CDS": "CDS",
            "BCD": "BCD",
            "MCX": "MCX"
        },
        "exchangeSegments": {
            "NSE": "EQUITY",
            "BSE": "EQUITY",
            "NFO": "FNO",
            "BFO": "FNO",
            "CDS": "CDS",
            "BCD": "CDS",
            "MCX": "MCX"
        },
        "segments": {
            "EQUITY": "equity",
            "COMMODITY": "commodity"
        },
        "transactionTypes": {
            "BUY": "BUY",
            "SELL": "SELL"
        },
        "positionTypes": {
            "DAY": "day",
            "OVERNIGHT": "overnight"
        },
        "products": {
            "CNC":  "CNC",
            "MIS":  "MIS",
            "NRML": "NRML",
            "MTF":  "MTF"
        },
        "orderTypes": {
            "MARKET": "MARKET",
            "LIMIT":  "LIMIT",
            "SL":     "SL",
            "SL_M":   "SL-M"
        },
        "varieties": {
            "REGULAR": "regular",
            "AMO":     "amo",
            "CO":      "co",
            "ICEBERG": "iceberg",
            "AUCTION": "auction"
        },
        "validities": {
            "DAY": "DAY",
            "IOC": "IOC",
            "TTL": "TTL"
        },
        "gttTypes": {
            "SINGLE": "single",
            "OCO":    "two-leg"
        }
    }
    $json$::jsonb,

    -- FIELD RULES
    $json$
    {
        "orderTypes": {
            "MARKET": {
                "requiresPrice": false,
                "requiresTriggerPrice": false,
                "supportsMarketProtection": true,
                "priceMustBeZero": true
            },
            "LIMIT": {
                "requiresPrice": true,
                "requiresTriggerPrice": false,
                "supportsMarketProtection": false,
                "priceMustBeZero": false
            },
            "SL": {
                "requiresPrice": true,
                "requiresTriggerPrice": true,
                "supportsMarketProtection": false,
                "priceMustBeZero": false
            },
            "SL_M": {
                "requiresPrice": false,
                "requiresTriggerPrice": true,
                "supportsMarketProtection": true,
                "priceMustBeZero": true
            }
        },
        "varieties": {
            "REGULAR": {},
            "AMO": {},
            "CO": {
                "requiredFields": ["triggerPrice"],
                "allowedProducts": ["MIS"]
            },
            "ICEBERG": {
                "requiredFields": ["icebergLegs", "icebergQuantity"]
            },
            "AUCTION": {
                "requiredFields": ["auctionNumber"]
            }
        },
        "products": {
            "CNC":  { "allowedSegments": ["EQUITY"] },
            "NRML": { "allowedSegments": ["FNO", "MCX", "CDS"] },
            "MIS":  { "allowedSegments": ["EQUITY", "FNO", "MCX", "CDS"] },
            "MTF":  { "allowedSegments": ["EQUITY"] }
        },
        "validities": {
            "DAY": {},
            "IOC": {},
            "TTL": { "requiresValidityTtl": true }
        },
        "gttTypes": {
            "SINGLE": { "legCount": 1 },
            "OCO":    { "legCount": 2 }
        }
    }
    $json$::jsonb,

    -- RATE LIMITS
    $json$
    {
        "ordersPerSecond": 10,
        "ordersPerMinute": 400,
        "ordersPerDay": 5000,
        "maxModificationsPerOrder": 25,
        "quoteRequestsPerSecond": 1,
        "historicalRequestsPerSecond": 3,
        "generalRequestsPerSecond": 10
    }
    $json$::jsonb
);

----------------------------------

