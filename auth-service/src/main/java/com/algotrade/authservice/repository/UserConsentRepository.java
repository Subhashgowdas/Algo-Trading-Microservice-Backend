package com.algotrade.authservice.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.algotrade.authservice.entity.UserConsent;

public interface UserConsentRepository extends JpaRepository<UserConsent, Long> {

	List<UserConsent> findByUserIdOrderByRecordedAtDesc(long userId);
}
