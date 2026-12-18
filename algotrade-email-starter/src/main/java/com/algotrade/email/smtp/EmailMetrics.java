package com.algotrade.email.smtp;

/** Counts sends and failures; Micrometer when the service has it, otherwise nothing. */
public interface EmailMetrics {

	EmailMetrics NONE = new EmailMetrics() {
		@Override
		public void sent(String provider, String category) {
		}

		@Override
		public void failed(String category, String reason) {
		}
	};

	void sent(String provider, String category);

	void failed(String category, String reason);
}
