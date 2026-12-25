package com.algotrade.authservice.service.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.authservice.dto.RoleAdminDtos.CreateRoleRequest;
import com.algotrade.authservice.dto.RoleAdminDtos.UpdateRoleRequest;
import com.algotrade.authservice.entity.Permission;
import com.algotrade.authservice.entity.Role;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.exception.RoleAdminException;
import com.algotrade.authservice.repository.PermissionRepository;
import com.algotrade.authservice.repository.RoleRepository;
import com.algotrade.authservice.repository.UserRepository;

class RoleAdminServiceTest {

	private static final Set<String> KNOWN = Set.of("broker:read", "broker:trade", "broker:admin", "roles:manage",
			"settings:defaults", "settings:own");

	private final RoleRepository roles = mock(RoleRepository.class);
	private final PermissionRepository permissions = mock(PermissionRepository.class);
	private final UserRepository users = mock(UserRepository.class);
	private final RoleAdminService service = new RoleAdminService(roles, permissions, users);

	private Role userRole;
	private Role adminRole;

	@BeforeEach
	void setUp() {
		when(permissions.findAllById(any())).thenAnswer(call -> {
			Collection<String> asked = call.getArgument(0);
			return asked.stream().filter(KNOWN::contains).map(RoleAdminServiceTest::permission).toList();
		});
		userRole = role("ROLE_USER", true, Set.of("broker:read", "broker:trade"));
		userRole.setDefaultForNewUsers(true);
		adminRole = role("ROLE_ADMIN", true, KNOWN);
		when(roles.findByCode(anyString())).thenReturn(Optional.empty());
		when(roles.findByCode("ROLE_USER")).thenReturn(Optional.of(userRole));
		when(roles.findByCode("ROLE_ADMIN")).thenReturn(Optional.of(adminRole));
		when(roles.findByDefaultForNewUsersTrue()).thenReturn(Optional.of(userRole));
		when(roles.countActiveUsersWith("roles:manage")).thenReturn(1L);
	}

	@Test
	void createsARoleFromKnownPermissions() {
		var view = service.create(new CreateRoleRequest("ROLE_ANALYST", " Analyst ", "", Set.of("broker:read"), false, false));

		assertThat(view.code()).isEqualTo("ROLE_ANALYST");
		assertThat(view.name()).isEqualTo("Analyst");
		assertThat(view.description()).isNull();
		assertThat(view.permissions()).containsExactly("broker:read");
		verify(roles).lockRoleChanges(anyLong());
		verify(roles).save(any(Role.class));
	}

	@Test
	void refusesABadCodeAnExistingCodeAndUnknownPermissions() {
		assertCode(() -> service.create(new CreateRoleRequest("trader", "Trader", null, Set.of(), false, false)),
				"INVALID_ROLE_CODE");
		assertCode(() -> service.create(new CreateRoleRequest("ROLE_USER", "User", null, Set.of(), false, false)),
				"ROLE_EXISTS");
		assertCode(() -> service.create(new CreateRoleRequest("ROLE_X1", "X", null, Set.of("orders:fly"), false, false)),
				"UNKNOWN_PERMISSION");
		verify(roles, never()).save(any());
	}

	@Test
	void aNewDefaultRoleTakesTheFlagFromTheOldOne() {
		var view = service.create(new CreateRoleRequest("ROLE_TRIAL", "Trial", null, Set.of("broker:read"), true, false));

		assertThat(view.defaultForNewUsers()).isTrue();
		assertThat(userRole.isDefaultForNewUsers()).isFalse();
	}

	@Test
	void anEditFromAnOlderVersionIsRefused() {
		assertCode(() -> service.update("ROLE_USER", update(Set.of("broker:read"), true, 3)), "ROLE_CHANGED");
	}

	@Test
	void theDefaultRoleCannotJustStopBeingTheDefault() {
		assertCode(() -> service.update("ROLE_USER", update(Set.of("broker:read"), false, 0)), "DEFAULT_ROLE_REQUIRED");
	}

	@Test
	void updateReplacesThePermissions() {
		var view = service.update("ROLE_USER", update(Set.of("broker:read"), true, 0));

		assertThat(view.permissions()).containsExactly("broker:read");
		assertThat(userRole.getPermissions()).containsExactly("broker:read");
	}

	@Test
	void aChangeThatLeavesNobodyAbleToManageRolesIsRefused() {
		when(roles.countActiveUsersWith("roles:manage")).thenReturn(0L);

		assertCode(() -> service.update("ROLE_ADMIN", update(Set.of("broker:admin"), false, 0)), "LAST_ROLE_MANAGER");
	}

	@Test
	void systemDefaultAndHeldRolesCannotBeDeleted() {
		assertCode(() -> service.delete("ROLE_ADMIN"), "SYSTEM_ROLE");

		Role trial = role("ROLE_TRIAL", false, Set.of());
		trial.setDefaultForNewUsers(true);
		when(roles.findByCode("ROLE_TRIAL")).thenReturn(Optional.of(trial));
		assertCode(() -> service.delete("ROLE_TRIAL"), "DEFAULT_ROLE");

		Role analyst = role("ROLE_ANALYST", false, Set.of());

		when(roles.findByCode("ROLE_ANALYST")).thenReturn(Optional.of(analyst));
		when(roles.countActiveUsers((long) "ROLE_ANALYST".hashCode())).thenReturn(2L);
		assertCode(() -> service.delete("ROLE_ANALYST"), "ROLE_IN_USE");

		verify(roles, never()).delete(any());
		when(roles.countActiveUsers((long) "ROLE_ANALYST".hashCode())).thenReturn(0L);
		service.delete("ROLE_ANALYST");
		verify(roles).delete(analyst);
	}

	@Test
	void assigningRolesReplacesTheUsersRoles() {
		User user = User.builder().email("owner@example.com").password("hash").roles(new HashSet<>(Set.of(userRole)))
				.build();
		user.setId(7L);
		when(users.findWithRolesById(7L)).thenReturn(Optional.of(user));
		when(roles.findByCodeIn(Set.of("ROLE_ADMIN"))).thenReturn(List.of(adminRole));

		var view = service.setUserRoles(7L, Set.of("ROLE_ADMIN"));

		assertThat(view.roles()).containsExactly("ROLE_ADMIN");
		verify(roles).lockRoleChanges(anyLong());
	}

	@Test
	void assigningAnUnknownRoleIsRefused() {
		User user = User.builder().email("owner@example.com").password("hash").build();
		user.setId(7L);
		when(users.findWithRolesById(7L)).thenReturn(Optional.of(user));
		when(roles.findByCodeIn(Set.of("ROLE_GHOST"))).thenReturn(List.of());

		assertCode(() -> service.setUserRoles(7L, Set.of("ROLE_GHOST")), "UNKNOWN_ROLE");
	}

	@Test
	void aRoleWithoutAdminPermissionsCanBeOfferedAtSignup() {
		var view = service.create(new CreateRoleRequest("ROLE_ANALYST", "Analyst", null,
				Set.of("broker:read", "settings:own"), false, true));

		assertThat(view.openForSignup()).isTrue();
	}

	@Test
	void aRoleWithAnAdminPermissionIsNeverOfferedAtSignup() {
		for (String admin : List.of("roles:manage", "broker:admin", "settings:defaults")) {
			assertCode(() -> service.create(new CreateRoleRequest("ROLE_SNEAKY", "Sneaky", null,
					Set.of("broker:read", admin), false, true)), "ADMIN_ROLE_NOT_OPEN");
		}
		assertCode(() -> service.update("ROLE_ADMIN",
				new UpdateRoleRequest("Administrator", null, KNOWN, false, 0, true)), "ADMIN_ROLE_NOT_OPEN");
		verify(roles, never()).save(any());
	}

	@Test
	void anOpenRoleCannotLaterGainAnAdminPermission() {
		userRole.setOpenForSignup(true);

		assertCode(() -> service.update("ROLE_USER", update(Set.of("broker:read", "roles:manage"), true, 0)),
				"ADMIN_ROLE_NOT_OPEN");
	}

	@Test
	void updateWithoutTheSignupFlagKeepsIt() {
		userRole.setOpenForSignup(true);

		var view = service.update("ROLE_USER", update(Set.of("broker:read"), true, 0));

		assertThat(view.openForSignup()).isTrue();
	}

	// ---------------------------------------------------------------- helpers

	private static UpdateRoleRequest update(Set<String> permissions, boolean defaultForNewUsers, long expectedVersion) {
		return new UpdateRoleRequest("Name", null, permissions, defaultForNewUsers, expectedVersion, null);
	}

	private static Role role(String code, boolean system, Set<String> permissions) {
		Role role = new Role(code, code, null, permissions);
		ReflectionTestUtils.setField(role, "systemRole", system);
		ReflectionTestUtils.setField(role, "id", (long) code.hashCode());
		return role;
	}

	private static Permission permission(String code) {
		Permission permission = BeanUtils.instantiateClass(Permission.class);
		ReflectionTestUtils.setField(permission, "code", code);
		return permission;
	}

	private static void assertCode(Runnable call, String code) {
		assertThatThrownBy(call::run).isInstanceOfSatisfying(RoleAdminException.class,
				ex -> assertThat(ex.getCode()).isEqualTo(code));
	}
}
