package com.algotrade.orderservice.settings;

import java.util.Collection;
import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface SettingValueRepository extends JpaRepository<SettingValue, Long> {

	/** One user's rows and their roles' rows: everything needed to resolve that user's settings. */
	@Query("select v from SettingValue v where v.userId = :userId or v.roleCode in :roles order by v.id")
	List<SettingValue> findForUser(long userId, Collection<String> roles);

	/** A user with no roles: only their own rows. */
	List<SettingValue> findByUserIdOrderById(long userId);

	List<SettingValue> findByRoleCodeOrderById(String roleCode);

	List<SettingValue> findByUserIdOrderByIdDesc(long userId, Limit limit);

	List<SettingValue> findByUserIdAndSettingKeyOrderByIdDesc(long userId, String settingKey, Limit limit);

	List<SettingValue> findByRoleCodeOrderByIdDesc(String roleCode, Limit limit);

	List<SettingValue> findByRoleCodeAndSettingKeyOrderByIdDesc(String roleCode, String settingKey, Limit limit);
}
