package com.algotrade.authservice.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.algotrade.authservice.entity.User;

/** Users. Only ACTIVE users are visible: {@link User} carries {@code @SQLRestriction("status = 'ACTIVE'")}. */
public interface UserRepository extends JpaRepository<User, Long> {

	Optional<User> findByEmail(String email);

	boolean existsByEmail(String email);
}
