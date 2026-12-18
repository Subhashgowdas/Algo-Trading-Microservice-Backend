package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.time.Instant;

/** The latest traded price of an instrument and when it was seen. */
public record Quote(String instrument, BigDecimal lastPrice, Instant at) {}
