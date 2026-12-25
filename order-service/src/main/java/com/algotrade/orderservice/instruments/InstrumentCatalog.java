package com.algotrade.orderservice.instruments;

import java.util.List;

import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;
import com.algotrade.orderservice.instruments.InstrumentDtos.ListStatus;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchResult;

/**
 * A broker's instrument list, kept by market-data-service (one owner): searched, checked and loaded
 * there. Nothing here waits for a load: an old list answers while the new one loads in the background
 * with the named user's broker login.
 */
public interface InstrumentCatalog {

	/** One instrument by name (null when the list does not have it), and the state of the list. */
	record Found(InstrumentView item, ListStatus list) {}

	/**
	 * @param words in capitals, 1 to 4
	 * @throws com.algotrade.orderservice.broker.model.BrokerDataException UNAVAILABLE when the list cannot be read
	 */
	SearchResult search(long userId, String brokerCode, List<String> words, String exchange, int limit);

	ListStatus status(long userId, String brokerCode);

	/** "Load now", in the background. */
	ListStatus refresh(long userId, String brokerCode);

	/** @param userId null: the list as it is; else an old list starts loading with the user's login */
	Found find(Long userId, String brokerCode, String instrument);

	/** No list anywhere: every answer says {@code why}. */
	static InstrumentCatalog off(String why) {
		return new InstrumentCatalog() {
			private ListStatus status(String brokerCode) {
				return new ListStatus(brokerCode, null, 0, false, false, why);
			}

			@Override
			public SearchResult search(long userId, String brokerCode, List<String> words, String exchange, int limit) {
				return new SearchResult(List.of(), status(brokerCode));
			}

			@Override
			public ListStatus status(long userId, String brokerCode) {
				return status(brokerCode);
			}

			@Override
			public ListStatus refresh(long userId, String brokerCode) {
				return status(brokerCode);
			}

			@Override
			public Found find(Long userId, String brokerCode, String instrument) {
				return new Found(null, status(brokerCode));
			}
		};
	}
}
