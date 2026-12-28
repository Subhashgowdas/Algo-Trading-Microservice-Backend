package com.algotrade.orderservice.reports;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface AccountValueRepository extends JpaRepository<AccountValue, Long> {

	Optional<AccountValue> findByUserIdAndBrokerCodeAndDay(long userId, String brokerCode, LocalDate day);

	List<AccountValue> findByUserIdAndBrokerCodeAndDayBetweenOrderByDay(long userId, String brokerCode, LocalDate from,
			LocalDate to);
}
