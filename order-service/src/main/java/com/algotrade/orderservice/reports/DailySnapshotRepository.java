package com.algotrade.orderservice.reports;

import java.time.LocalDate;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DailySnapshotRepository extends JpaRepository<DailySnapshot, Long> {

	boolean existsByUserIdAndBrokerCodeAndDay(long userId, String brokerCode, LocalDate day);

	List<DailySnapshot> findByUserIdAndDayBetweenOrderByDayAscBrokerCodeAsc(long userId, LocalDate from, LocalDate to);
}
