package com.algotrade.marketdata.broker;

/**
 * A broker whose market data this service reads.
 *
 * @param code    as every service writes it, e.g. FYERS
 * @param name    as people write it, e.g. Fyers
 * @param setting the setting that turns its data on
 */
public record Broker(String code, String name, String setting) {}
