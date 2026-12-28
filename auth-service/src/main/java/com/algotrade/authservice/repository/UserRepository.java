package com.algotrade.authservice.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.algotrade.authservice.entity.User;

/** Users. Only ACTIVE users are visible: {@link User} carries {@code @SQLRestriction("status = 'ACTIVE'")}. */
public interface UserRepository extends JpaRepository<User, Long> {

	Optional<User> findByEmail(String email);

	/** With the roles, for the role admin screen. */
	@EntityGraph(attributePaths = "roles")
	Optional<User> findWithRolesByEmail(String email);

	@EntityGraph(attributePaths = "roles")
	Optional<User> findWithRolesById(long id);

	boolean existsByEmail(String email);

	/** Includes blocked and deleted users (native SQL bypasses the ACTIVE-only restriction). */
	@Query(value = "SELECT EXISTS (SELECT 1 FROM users WHERE email = :email)", nativeQuery = true)
	boolean existsByEmailInAnyStatus(String email);
}
