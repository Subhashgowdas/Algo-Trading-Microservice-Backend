package com.algotrade.orderservice.settings;

import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/** Rows always come oldest first (by id): the order {@link SettingsSnapshot} reads them in. */
public interface SettingValueRepository extends JpaRepository<SettingValue, Long> {

	/** The platform's rows and one user's rows: everything needed to resolve that user's settings. */
	@Query("select v from SettingValue v where v.userId is null or v.userId = :userId order by v.id")
	List<SettingValue> findPlatformAndUser(long userId);

	@Query("select v from SettingValue v where v.userId is null order by v.id")
	List<SettingValue> findPlatform();

	List<SettingValue> findByUserIdOrderByIdDesc(long userId, Limit limit);

	List<SettingValue> findByUserIdAndSettingKeyOrderByIdDesc(long userId, String settingKey, Limit limit);

	List<SettingValue> findByUserIdIsNullOrderByIdDesc(Limit limit);

	List<SettingValue> findByUserIdIsNullAndSettingKeyOrderByIdDesc(String settingKey, Limit limit);
}
