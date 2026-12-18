package com.algotrade.orderservice.paper;

import java.math.BigDecimal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code app.paper}: the money a new paper account starts with. */
@ConfigurationProperties("app.paper")
public record PaperProperties(@DefaultValue("1000000") BigDecimal startingCapital) {}
