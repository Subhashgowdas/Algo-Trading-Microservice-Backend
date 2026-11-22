package com.algotrade.broker_service.service;

import com.algotrade.broker_service.dto.BrokerMetaDataConfig;

public interface BrokerRegistryService {

	void onStartup();

	void refreshAllBrokers();

	BrokerMetaDataConfig getBroker(String brokerCode);

	void evictBroker(String brokerCode);

	void refreshBroker(String brokerCode);
}
