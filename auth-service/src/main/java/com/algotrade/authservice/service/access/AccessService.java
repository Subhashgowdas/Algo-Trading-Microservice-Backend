package com.algotrade.authservice.service.access;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.authservice.dto.RoleAdminDtos.SignupRoleView;
import com.algotrade.authservice.entity.Role;
import com.algotrade.authservice.exception.RoleAdminException;
import com.algotrade.authservice.repository.RoleRepository;

/** A user's roles and permissions, read from the database for every token issued. */
@Service
public class AccessService {

	private final RoleRepository roles;

	public AccessService(RoleRepository roles) {
		this.roles = roles;
	}

	@Transactional(readOnly = true)
	public UserAccess accessOf(long userId) {
		return UserAccess.of(roles.grantsOf(userId));
	}

	/** The role a new sign-up gets when they choose none: whichever role admins marked as the default. */
	@Transactional(readOnly = true)
	public Role defaultRole() {
		return roles.findByDefaultForNewUsersTrue()
				.orElseThrow(() -> new IllegalStateException("No role is marked default_for_new_users"));
	}

	/** Roles a new user may choose on the sign-up page (never an admin role). */
	@Transactional(readOnly = true)
	public List<SignupRoleView> signupRoles() {
		return roles.findByOpenForSignupTrueOrderByName().stream()
				.map(role -> new SignupRoleView(role.getCode(), role.getName(), role.getDescription()))
				.toList();
	}

	/**
	 * The role a new user gets: the one they chose, which must be open for sign-up, or the default
	 * role when they chose none.
	 */
	@Transactional(readOnly = true)
	public Role signupRole(String chosen) {
		if (chosen == null || chosen.isBlank()) {
			return defaultRole();
		}
		return roles.findByCodeAndOpenForSignupTrue(chosen.trim())
				.orElseThrow(() -> RoleAdminException.invalid("ROLE_NOT_OFFERED",
						"That role cannot be chosen at sign-up."));
	}
}
