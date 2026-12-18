package com.algotrade.broker_service.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.algotrade.broker_service.entity.BrokerMetadataHistory;

public interface BrokerMetadataHistoryRepository extends JpaRepository<BrokerMetadataHistory, Long> {

	List<BrokerMetadataHistory> findByBrokerCodeOrderByVersionDesc(String brokerCode);

	Optional<BrokerMetadataHistory> findByBrokerCodeAndVersion(String brokerCode, long version);
}
