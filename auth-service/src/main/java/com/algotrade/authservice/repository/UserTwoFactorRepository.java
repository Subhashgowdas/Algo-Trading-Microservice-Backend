package com.algotrade.authservice.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.algotrade.authservice.entity.UserTwoFactor;

import jakarta.persistence.LockModeType;

public interface UserTwoFactorRepository extends JpaRepository<UserTwoFactor, Long> {

	/** With a row lock, so two checks of the same code run one after the other (replay protection). */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("SELECT t FROM UserTwoFactor t WHERE t.userId = :userId")
	Optional<UserTwoFactor> findForUpdate(@Param("userId") long userId);
}
