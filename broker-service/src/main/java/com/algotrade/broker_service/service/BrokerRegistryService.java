package com.algotrade.broker_service.service;

import com.algotrade.broker_service.dto.BrokerMetaDataConfig;

public interface BrokerRegistryService {

	void onStartup();

	void refreshAllBrokers();

	BrokerMetaDataConfig getBroker(String brokerCode);

	void evictBroker(String brokerCode);

	void refreshBroker(String brokerCode);

	/** A new version was published: reload it here and tell the other instances. */
	void published(String brokerCode);
}
