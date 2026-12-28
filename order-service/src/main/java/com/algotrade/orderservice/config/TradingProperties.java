package com.algotrade.orderservice.config;

import java.time.ZoneId;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code app.trading}: the exchange's time zone; "the next day" starts at midnight there. */
@ConfigurationProperties("app.trading")
public record TradingProperties(@DefaultValue("Asia/Kolkata") ZoneId zone) {}
