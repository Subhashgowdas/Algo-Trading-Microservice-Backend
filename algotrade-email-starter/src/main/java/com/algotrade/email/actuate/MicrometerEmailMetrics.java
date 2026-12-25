package com.algotrade.email.actuate;

import com.algotrade.email.smtp.EmailMetrics;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * {@code algotrade.email.sent} (tags provider, category) and {@code algotrade.email.failed} (tags
 * category, reason): enough to alert on a failure rate or on traffic moving to the backup provider.
 */
public final class MicrometerEmailMetrics implements EmailMetrics {

	private final MeterRegistry registry;

	public MicrometerEmailMetrics(MeterRegistry registry) {
		this.registry = registry;
	}

	@Override
	public void sent(String provider, String category) {
		registry.counter("algotrade.email.sent", "provider", provider, "category", category).increment();
	}

	@Override
	public void failed(String category, String reason) {
		registry.counter("algotrade.email.failed", "category", category, "reason", reason).increment();
	}
}
