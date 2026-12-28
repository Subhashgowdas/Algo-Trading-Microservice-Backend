package com.algotrade.orderservice.discipline;

/** The values of {@link RuleKey#DAILY_LOSS_SCOPE}. */
public enum DailyLossScope {
	/** One loss limit for the day across every broker. */
	ALL_BROKERS,
	/** Each broker has its own daily loss limit. */
	PER_BROKER
}
