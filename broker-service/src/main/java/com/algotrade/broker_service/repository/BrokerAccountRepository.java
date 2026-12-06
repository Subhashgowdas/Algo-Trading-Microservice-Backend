package com.algotrade.broker_service.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.algotrade.broker_service.entiry.BrokerAccount;

/** Every query is scoped by user id, so one user can never read another user's account. */
public interface BrokerAccountRepository extends JpaRepository<BrokerAccount, Long> {

	Optional<BrokerAccount> findByUserIdAndBrokerCode(Long userId, String brokerCode);

	List<BrokerAccount> findByUserIdOrderByBrokerCode(Long userId);
}
