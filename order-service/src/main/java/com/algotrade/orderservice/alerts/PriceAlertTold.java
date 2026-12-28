package com.algotrade.orderservice.alerts;

import com.algotrade.orderservice.alerts.PriceAlertDtos.PriceAlertView;

/** A user's price alert was crossed on the bound side: published in the transaction that keeps it. */
public record PriceAlertTold(long userId, PriceAlertView alert) {}
