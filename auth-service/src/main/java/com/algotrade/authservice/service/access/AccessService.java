package com.algotrade.authservice.service.access;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.authservice.entity.Role;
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

	/** The role a new sign-up gets: whichever role admins marked as the default. */
	@Transactional(readOnly = true)
	public Role defaultRole() {
		return roles.findByDefaultForNewUsersTrue()
				.orElseThrow(() -> new IllegalStateException("No role is marked default_for_new_users"));
	}
}
