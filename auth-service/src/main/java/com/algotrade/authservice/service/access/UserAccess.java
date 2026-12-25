package com.algotrade.authservice.service.access;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;

import com.algotrade.authservice.repository.RoleRepository.Grant;
import com.algotrade.security.token.Scopes;

/**
 * What goes in a user's token: their role codes and the union of the roles' permissions.
 * {@link Scopes#PROFILE} is always there: every user can manage their own account, whatever
 * their roles. Both lists are sorted, so the same access always gives the same token claims.
 */
public record UserAccess(List<String> roles, List<String> scopes) {

	public UserAccess {
		roles = List.copyOf(roles);
		scopes = List.copyOf(scopes);
	}

	public static UserAccess of(Collection<Grant> grants) {
		TreeSet<String> roles = new TreeSet<>();
		TreeSet<String> permissions = new TreeSet<>();
		for (Grant grant : grants) {
			roles.add(grant.getRole());
			if (grant.getPermission() != null) {
				permissions.add(grant.getPermission());
			}
		}
		permissions.remove(Scopes.PROFILE);
		List<String> scopes = new ArrayList<>(permissions.size() + 1);
		scopes.add(Scopes.PROFILE);
		scopes.addAll(permissions);
		return new UserAccess(List.copyOf(roles), scopes);
	}

	public String scope() {
		return String.join(" ", scopes);
	}
}
