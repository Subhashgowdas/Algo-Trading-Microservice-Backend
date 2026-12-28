package com.algotrade.notification.alerts;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.notification.clients.Page;
import com.algotrade.notification.clients.TradingMode;

/**
 * Reads what happened in order-service from where an alert stopped last time. The emails of a page and the place
 * reached are stored together, so nothing is missed or written twice. An alert starts from where things are when it
 * is first configured.
 */
@Component
class AlertFeed {

	private final JournalCursors cursors;
	private final TransactionTemplate transaction;

	AlertFeed(JournalCursors cursors, TransactionTemplate transaction) {
		this.cursors = cursors;
		this.transaction = transaction;
	}

	/**
	 * @param read  the page after an id; after null: only where things are now
	 * @param write puts the emails about a page's lines in the outbox
	 */
	<L> void follow(String template, TradingMode mode, Function<Long, ? extends Page<L>> read, Consumer<List<L>> write) {
		Long after = cursors.get(template, mode);
		while (true) {
			Page<L> page = read.apply(after);
			if (after != null && page.next() == after) {
				return;
			}
			transaction.executeWithoutResult(status -> {
				write.accept(page.lines());
				cursors.set(template, mode, page.next());
			});
			after = page.next();
		}
	}
}
