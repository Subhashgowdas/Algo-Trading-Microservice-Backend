package com.algotrade.authservice.service.access;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.algotrade.authservice.repository.RoleRepository.Grant;

class UserAccessTest {

	@Test
	void mergesThePermissionsOfEveryRoleOnceSortedWithProfileFirst() {
		UserAccess access = UserAccess.of(List.of(
				grant("ROLE_USER", "broker:trade"), grant("ROLE_USER", "broker:read"),
				grant("ROLE_ANALYST", "broker:read"), grant("ROLE_ANALYST", null)));

		assertThat(access.roles()).containsExactly("ROLE_ANALYST", "ROLE_USER");
		assertThat(access.scope()).isEqualTo("profile broker:read broker:trade");
	}

	@Test
	void userWithoutRolesCanStillManageTheirOwnAccount() {
		UserAccess access = UserAccess.of(List.of());

		assertThat(access.roles()).isEmpty();
		assertThat(access.scopes()).containsExactly("profile");
	}

	static Grant grant(String role, String permission) {
		return new Grant() {
			@Override
			public String getRole() {
				return role;
			}

			@Override
			public String getPermission() {
				return permission;
			}
		};
	}
}
