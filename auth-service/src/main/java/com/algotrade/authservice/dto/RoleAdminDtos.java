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
			boolean systemRole, boolean defaultForNewUsers, boolean openForSignup, long users, long version) {}

	/** A role offered on the sign-up page (public, so no permissions or counts). */
	public record SignupRoleView(String code, String name, String description) {}

	/** {@code code}: ROLE_ then capitals, digits and underscores, e.g. ROLE_TRADER; never changes. */
	public record CreateRoleRequest(
			@NotBlank @Size(max = 50) String code,
			@NotBlank @Size(max = 100) String name,
			@Size(max = 500) String description,
			@NotNull Set<@NotBlank String> permissions,
			boolean defaultForNewUsers,
			boolean openForSignup) {}

	/**
	 * {@code expectedVersion}: the version the editor started from; a newer one gives 409.
	 * {@code openForSignup}: null keeps the current value.
	 */
	public record UpdateRoleRequest(
			@NotBlank @Size(max = 100) String name,
			@Size(max = 500) String description,
			@NotNull Set<@NotBlank String> permissions,
			boolean defaultForNewUsers,
			long expectedVersion,
			Boolean openForSignup) {}

	public record UserRolesView(long id, String email, List<String> roles) {}

	public record SetUserRolesRequest(@NotNull Set<@NotBlank String> roles) {}
}
