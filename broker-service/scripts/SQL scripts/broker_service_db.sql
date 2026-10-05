CREATE DATABASE algotrade_broker_db
    WITH 
    ENCODING = 'UTF8'
    LC_COLLATE = 'en_US.UTF-8'
    LC_CTYPE = 'en_US.UTF-8'
    TEMPLATE = template0;

------------------------------------

CREATE TABLE broker_metadata (
    broker_id              BIGSERIAL PRIMARY KEY,
    broker_code     VARCHAR(50) UNIQUE NOT NULL,
    display_name    VARCHAR(100) NOT NULL,

    base_url        VARCHAR(255) NOT NULL,
    auth_url        VARCHAR(255) NOT NULL,

    endpoints       JSONB NOT NULL,
    capabilities    JSONB NOT NULL,
    dictionary      JSONB NOT NULL,
    field_rules     JSONB NOT NULL,
    rate_limits     JSONB NOT NULL,

    -- Columns managed by your BaseEntity
    status          VARCHAR(20) NOT NULL DEFAULT 'ACTV',
    created_at      TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,

    -- Enforce uppercase to prevent bugs
    CONSTRAINT chk_broker_code_upper 
        CHECK (broker_code = UPPER(broker_code))
);

CREATE INDEX idx_broker_metadata_code   ON broker_metadata(broker_code);
CREATE INDEX idx_broker_metadata_status ON broker_metadata(status);

---------seed Data for "broker_metadata" table ---------------

INSERT INTO broker_metadata (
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

    -- ENDPOINTS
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
            "place":           { "method": "POST",   "path": "/orders/{variety}" },
            "modify":          { "method": "PUT",    "path": "/orders/{variety}/{order_id}" },
            "cancel":          { "method": "DELETE", "path": "/orders/{variety}/{order_id}" },
            "order_book":      { "method": "GET",    "path": "/orders" },
            "history":         { "method": "GET",    "path": "/orders/{order_id}" },
            "trades_all":      { "method": "GET",    "path": "/trades" },
            "trades_by_order": { "method": "GET",    "path": "/orders/{order_id}/trades" }
        },
        "portfolio": {
            "holdings":          { "method": "GET", "path": "/portfolio/holdings" },
            "positions":         { "method": "GET", "path": "/portfolio/positions" },
            "convert_position":  { "method": "PUT", "path": "/portfolio/positions" }
        },
        "gtt": {
            "place":      { "method": "POST",   "path": "/gtt/triggers" },
            "list":       { "method": "GET",    "path": "/gtt/triggers" },
            "get_single": { "method": "GET",    "path": "/gtt/triggers/{id}" },
            "modify":     { "method": "PUT",    "path": "/gtt/triggers/{id}" },
            "delete":     { "method": "DELETE", "path": "/gtt/triggers/{id}" }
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
        "mtf": {
            "allowedExchanges": ["NSE", "BSE"]
        },
        "autoSlice": true,
        "auctionSupport": true,
        "gttSupport": true,
        "amoSupport": true,
        "coSupport": true
    }
    $json$::jsonb,

    -- DICTIONARY
    $json$
    {
        "exchanges": {
            "NSE": "NSE", "BSE": "BSE", "NFO": "NFO",
            "BFO": "BFO", "CDS": "CDS", "MCX": "MCX"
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
                "requiresMarketProtection": true,
                "priceMustBeZero": true
            },
            "LIMIT": {
                "requiresPrice": true,
                "requiresTriggerPrice": false,
                "requiresMarketProtection": false,
                "priceMustBeZero": false
            },
            "SL": {
                "requiresPrice": true,
                "requiresTriggerPrice": true,
                "requiresMarketProtection": false,
                "priceMustBeZero": false
            },
            "SL_M": {
                "requiresPrice": false,
                "requiresTriggerPrice": true,
                "requiresMarketProtection": true,
                "priceMustBeZero": true
            }
        },
        "varieties": {
            "REGULAR": {},
            "AMO": {
                "excludedWith": ["CO", "ICEBERG"]
            },
            "CO": {
                "requiredFields": ["triggerPrice"],
                "allowedProducts": ["MIS"],
                "excludedWith": ["AMO", "ICEBERG"]
            },
            "ICEBERG": {
                "requiredFields": ["icebergLegs", "icebergQuantity"],
                "excludedWith": ["AMO", "CO"]
            },
            "AUCTION": {
                "requiredFields": ["auctionNumber"]
            }
        },
        "products": {
            "CNC":  { "allowedSegments": ["EQUITY"] },
            "NRML": { "allowedSegments": ["FNO", "MCX", "CDS"] },
            "MIS":  { "allowedSegments": ["EQUITY", "FNO", "MCX", "CDS"] },
            "MTF":  {
                "allowedSegments": ["EQUITY"],
                "allowedTransactionTypes": ["BUY"]
            }
        },
        "validities": {
            "DAY": {},
            "IOC": {},
            "TTL": { "requiresValidityTtl": true }
        }
    }
    $json$::jsonb,

    -- RATE LIMITS
    $json$
    {
        "ordersPerSecond": 10,
        "ordersPerMinute": 400,
        "historicalRequestsPerSecond": 3
    }
    $json$::jsonb
);

----------------------------------

