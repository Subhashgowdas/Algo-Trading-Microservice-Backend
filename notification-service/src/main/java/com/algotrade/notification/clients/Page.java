package com.algotrade.notification.clients;

import java.util.List;

/** Something order-service gives in the order it happened, a part at a time. */
public interface Page<L> {

	/** The oldest first. */
	List<L> lines();

	/** Ask after this next time. */
	long next();
}
