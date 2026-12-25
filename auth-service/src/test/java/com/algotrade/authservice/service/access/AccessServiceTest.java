package com.algotrade.authservice.service.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.authservice.entity.Role;
import com.algotrade.authservice.exception.RoleAdminException;
import com.algotrade.authservice.repository.RoleRepository;

class AccessServiceTest {

	private final RoleRepository roles = mock(RoleRepository.class);
	private final AccessService access = new AccessService(roles);

	private final Role user = new Role("ROLE_USER", "User", "Trades", Set.of("broker:read"));
	private final Role trader = new Role("ROLE_TRADER", "Trader", "Sets own rules", Set.of("settings:own"));

	@BeforeEach
	void setUp() {
		user.setDefaultForNewUsers(true);
		user.setOpenForSignup(true);
		trader.setOpenForSignup(true);
		when(roles.findByDefaultForNewUsersTrue()).thenReturn(Optional.of(user));
		when(roles.findByOpenForSignupTrueOrderByName()).thenReturn(List.of(trader, user));
		when(roles.findByCodeAndOpenForSignupTrue(anyString())).thenReturn(Optional.empty());
		when(roles.findByCodeAndOpenForSignupTrue("ROLE_TRADER")).thenReturn(Optional.of(trader));
	}

	@Test
	void listsTheOpenRolesWithoutTheirPermissions() {
		assertThat(access.signupRoles())
				.extracting(view -> view.code())
				.containsExactly("ROLE_TRADER", "ROLE_USER");
	}

	@Test
	void noChoiceGivesTheDefaultRole() {
		assertThat(access.signupRole(null)).isSameAs(user);
		assertThat(access.signupRole("  ")).isSameAs(user);
	}

	@Test
	void anOpenRoleCanBeChosen() {
		assertThat(access.signupRole(" ROLE_TRADER ")).isSameAs(trader);
	}

	@Test
	void aRoleThatIsNotOpenIsRefused() {
		assertThatThrownBy(() -> access.signupRole("ROLE_ADMIN"))
				.isInstanceOfSatisfying(RoleAdminException.class,
						ex -> assertThat(ex.getCode()).isEqualTo("ROLE_NOT_OFFERED"));
	}
}
