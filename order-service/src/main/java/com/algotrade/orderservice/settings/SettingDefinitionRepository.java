package com.algotrade.orderservice.settings;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface SettingDefinitionRepository extends JpaRepository<SettingDefinition, String> {

	List<SettingDefinition> findAllByOrderByDisplayOrder();
}
