package com.algotrade.orderservice.settings;

import java.util.Collection;
import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface SettingLockRepository extends JpaRepository<SettingLock, Long> {

	/** The locks on one user and on their roles, oldest first. */
	@Query("select l from SettingLock l where l.userId = :userId or l.roleCode in :roles order by l.id")
	List<SettingLock> findForUser(long userId, Collection<String> roles);

	List<SettingLock> findByUserIdOrderById(long userId);

	List<SettingLock> findByRoleCodeOrderById(String roleCode);

	List<SettingLock> findByUserIdOrderByIdDesc(long userId, Limit limit);

	List<SettingLock> findByRoleCodeOrderByIdDesc(String roleCode, Limit limit);
}
