package com.algotrade.authservice.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.algotrade.authservice.entity.Permission;

public interface PermissionRepository extends JpaRepository<Permission, String> {

	List<Permission> findAllByOrderByCode();
}
