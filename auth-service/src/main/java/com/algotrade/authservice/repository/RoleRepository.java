package com.algotrade.authservice.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.algotrade.authservice.entity.Role;

public interface RoleRepository extends JpaRepository<Role, Long> {

	/** One row per (role, permission) of a user; {@code permission} is null for a role without any. */
	interface Grant {
		String getRole();

		String getPermission();
	}

	interface RoleUsers {
		Long getRoleId();

		long getUsers();
	}

	/**
	 * Everything a token needs, in one indexed query (user_roles primary key, then roles and
	 * role_permissions primary keys). Run on every login and refresh, so nothing is cached and a
	 * change shows up at the user's next refresh.
	 */
	@Query(value = """
			SELECT r.code AS role, rp.permission_code AS permission
			FROM user_roles ur
			JOIN roles r ON r.id = ur.role_id
			LEFT JOIN role_permissions rp ON rp.role_id = r.id
			WHERE ur.user_id = :userId
			""", nativeQuery = true)
	List<Grant> grantsOf(long userId);

	@EntityGraph(attributePaths = "permissions")
	List<Role> findAllByOrderByCode();

	@EntityGraph(attributePaths = "permissions")
	Optional<Role> findByCode(String code);

	List<Role> findByCodeIn(Collection<String> codes);

	Optional<Role> findByDefaultForNewUsersTrue();

	List<Role> findByOpenForSignupTrueOrderByName();

	Optional<Role> findByCodeAndOpenForSignupTrue(String code);

	/** Active users per role. */
	@Query(value = """
			SELECT ur.role_id AS "roleId", count(*) AS users
			FROM user_roles ur JOIN users u ON u.id = ur.user_id AND u.status = 'ACTIVE'
			GROUP BY ur.role_id
			""", nativeQuery = true)
	List<RoleUsers> countActiveUsers();

	@Query(value = """
			SELECT count(*) FROM user_roles ur JOIN users u ON u.id = ur.user_id AND u.status = 'ACTIVE'
			WHERE ur.role_id = :roleId
			""", nativeQuery = true)
	long countActiveUsers(long roleId);

	/** Active users holding a permission through any of their roles. */
	@Query(value = """
			SELECT count(DISTINCT ur.user_id)
			FROM user_roles ur
			JOIN role_permissions rp ON rp.role_id = ur.role_id AND rp.permission_code = :permission
			JOIN users u ON u.id = ur.user_id AND u.status = 'ACTIVE'
			""", nativeQuery = true)
	long countActiveUsersWith(String permission);

	/**
	 * Serialises role changes until the transaction ends (a PostgreSQL advisory lock). They are
	 * rare, and it makes "someone can still manage roles" a check no concurrent change can undo.
	 */
	@Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(:key)) AS locked", nativeQuery = true)
	int lockRoleChanges(long key);
}
