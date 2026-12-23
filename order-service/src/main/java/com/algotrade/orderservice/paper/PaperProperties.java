package com.algotrade.orderservice.paper;

import java.math.BigDecimal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.paper}: the money a new paper account starts with, and the broker whose live feed
 * prices paper trades (each trader's own login to it; none set: typed prices only).
 */
@ConfigurationProperties("app.paper")
public record PaperProperties(@DefaultValue("1000000") BigDecimal startingCapital, String priceFeed) {}
