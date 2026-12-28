package com.algotrade.marketdata.instruments;

import java.time.Instant;

/**
 * Where the instrument list stands.
 *
 * @param loadedAt null when it was never loaded
 * @param fresh    loaded since the broker's latest list came out ({@code fresh-from})
 * @param loading  a download is under way
 * @param problem  why the last download failed (e.g. not logged in to Zerodha), or null
 */
public record ListState(Instant loadedAt, int count, boolean fresh, boolean loading, String problem) {}
