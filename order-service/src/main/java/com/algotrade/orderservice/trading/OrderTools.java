package com.algotrade.orderservice.trading;

import java.time.Clock;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.OrderRateGate;
import com.algotrade.orderservice.charges.ChargesService;
import com.algotrade.orderservice.config.ProtectionProperties;
import com.algotrade.orderservice.config.StrategyProperties;
import com.algotrade.orderservice.paper.PaperAccounts;
import org.springframework.context.ApplicationEventPublisher;

/** What the parts of the {@link OrderManager} are built with. */
record OrderTools(BrokerRegistry brokers, TradePlanRepository plans, BrokerOrderRepository orders,
		OrderChangeRepository changes, GttTriggerRepository gtts, OptionStrategyRepository strategies,
		ProtectionProperties protectionSettings, StrategyProperties strategySettings, PaperAccounts accounts,
		AccountLocks locks, Journal journal, Clock clock, ChargesService charges, ApplicationEventPublisher events,
		OrderWork work, OrderRateGate rateGate, ExpiryHours expiries) {}
