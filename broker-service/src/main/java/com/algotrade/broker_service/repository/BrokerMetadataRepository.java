package com.algotrade.broker_service.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.algotrade.broker_service.dto.MetadataVersion;
import com.algotrade.broker_service.entity.BrokerMetadata;
import com.algotrade.broker_service.entity.EntityStatus;

import jakarta.persistence.LockModeType;

public interface BrokerMetadataRepository extends JpaRepository<BrokerMetadata, Long> {

	List<BrokerMetadata> findByStatus(EntityStatus status);

	Optional<BrokerMetadata> findByBrokerCodeAndStatus(String brokerCode, EntityStatus status);

	Optional<BrokerMetadata> findByBrokerCode(String brokerCode);

	List<BrokerMetadata> findAllByOrderByBrokerCode();

	/** The row locked until the transaction ends, so two publishes of one broker run one after the other. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select m from BrokerMetadata m where m.brokerCode = :code")
	Optional<BrokerMetadata> findForUpdate(@Param("code") String brokerCode);

	/** Every broker's version and status: one small query, for the once-a-minute change check. */
	@Query("select new com.algotrade.broker_service.dto.MetadataVersion(m.brokerCode, m.version, m.status) from BrokerMetadata m")
	List<MetadataVersion> findVersions();
}
