package com.algotrade.marketdata.candles;

import java.util.List;

/** A read's answer. @param live whether live ticks are folded into today's candles */
public record Candles(String broker, String instrument, String interval, boolean continuous, List<Candle> candles,
		boolean live) {}
