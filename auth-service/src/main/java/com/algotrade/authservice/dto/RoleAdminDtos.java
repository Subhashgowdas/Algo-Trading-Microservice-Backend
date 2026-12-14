package com.algotrade.authservice.dto;

import java.util.List;
import java.util.Set;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Bodies of the role admin API ({@code /api/admin/**}). */
public final class RoleAdminDtos {

	private RoleAdminDtos() {}

	public record PermissionView(String code, String description) {}

	/** {@code users}: active users holding the role. {@code version}: send back as expectedVersion. */
	public record RoleView(String code, String name, String description, List<String> permissions,
			boolean systemRole, boolean defaultForNewUsers, long users, long version) {}

	/** {@code code}: ROLE_ then capitals, digits and underscores, e.g. ROLE_TRADER; never changes. */
	public record CreateRoleRequest(
			@NotBlank @Size(max = 50) String code,
			@NotBlank @Size(max = 100) String name,
			@Size(max = 500) String description,
			@NotNull Set<@NotBlank String> permissions,
			boolean defaultForNewUsers) {}

	/** {@code expectedVersion}: the version the editor started from; a newer one gives 409. */
	public record UpdateRoleRequest(
			@NotBlank @Size(max = 100) String name,
			@Size(max = 500) String description,
			@NotNull Set<@NotBlank String> permissions,
			boolean defaultForNewUsers,
			long expectedVersion) {}

	public record UserRolesView(long id, String email, List<String> roles) {}

	public record SetUserRolesRequest(@NotNull Set<@NotBlank String> roles) {}
}
