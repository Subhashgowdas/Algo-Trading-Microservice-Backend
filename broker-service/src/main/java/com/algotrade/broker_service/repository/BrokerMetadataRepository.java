package com.algotrade.broker_service.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import com.algotrade.broker_service.entiry.BrokerMetadata;
import com.algotrade.broker_service.entiry.EntityStatus;

@Repository
public interface BrokerMetadataRepository extends JpaRepository<BrokerMetadata, Long>{
	
	List<BrokerMetadata> findByStatus(EntityStatus status);
	
	Optional<BrokerMetadata> findByBrokerCodeAndStatus(String brokerCode,EntityStatus status);
	
}
