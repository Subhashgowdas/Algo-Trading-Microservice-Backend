package com.algotrade.orderservice.killswitch;

import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

public interface KillSwitchEventRepository extends JpaRepository<KillSwitchEvent, Long> {

	List<KillSwitchEvent> findByUserIdOrderByIdDesc(long userId, Limit limit);
}
