package com.algotrade.orderservice.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Runs the order reconciler. {@code app.trading.reconciler.enabled=false} turns it off (tests). */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "app.trading.reconciler.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {}
