package com.algotrade.authservice.service.access;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.authservice.dto.RoleAdminDtos.CreateRoleRequest;
import com.algotrade.authservice.dto.RoleAdminDtos.PermissionView;
import com.algotrade.authservice.dto.RoleAdminDtos.RoleView;
import com.algotrade.authservice.dto.RoleAdminDtos.UpdateRoleRequest;
import com.algotrade.authservice.dto.RoleAdminDtos.UserRolesView;
import com.algotrade.authservice.entity.Permission;
import com.algotrade.authservice.entity.Role;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.exception.RoleAdminException;
import com.algotrade.authservice.repository.PermissionRepository;
import com.algotrade.authservice.repository.RoleRepository;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.util.EmailAddresses;
import com.algotrade.security.token.Scopes;

/**
 * Roles and who holds them. Rules, all checked here:
 * <ul>
 *   <li>a role's code never changes; system roles (ROLE_USER, ROLE_TRADER, ROLE_ADMIN) cannot be deleted</li>
 *   <li>exactly one role is the default for new sign-ups; it moves, it is never just removed</li>
 *   <li>a role with an admin permission ({@link #ADMIN_PERMISSIONS}) is never offered at sign-up</li>
 *   <li>a role still held by an active user cannot be deleted</li>
 *   <li>after every change at least one active user can still manage roles (no lock-out)</li>
 *   <li>an edit made from an older version of a role is refused (two admins editing at once)</li>
 * </ul>
 * Changes reach a user's token at their next refresh (at most the access-token lifetime).
 */
@Service
@Transactional
public class RoleAdminService {

	private static final Pattern ROLE_CODE = Pattern.compile("^ROLE_[A-Z][A-Z0-9_]{1,44}$");
	private static final long ROLE_CHANGES_LOCK = 0x524f4c45L; // "ROLE"

	/** Permissions that make a role an admin role: such a role is only ever given by an admin. */
	static final Set<String> ADMIN_PERMISSIONS = Set.of(Scopes.ROLES_MANAGE, Scopes.BROKER_ADMIN, Scopes.SETTINGS_DEFAULTS);

	private final RoleRepository roles;
	private final PermissionRepository permissions;
	private final UserRepository users;

	public RoleAdminService(RoleRepository roles, PermissionRepository permissions, UserRepository users) {
		this.roles = roles;
		this.permissions = permissions;
		this.users = users;
	}

	@Transactional(readOnly = true)
	public List<PermissionView> permissions() {
		return permissions.findAllByOrderByCode().stream()
				.map(p -> new PermissionView(p.getCode(), p.getDescription()))
				.toList();
	}

	@Transactional(readOnly = true)
	public List<RoleView> roles() {
		Map<Long, Long> holders = roles.countActiveUsers().stream()
				.collect(Collectors.toMap(RoleRepository.RoleUsers::getRoleId, RoleRepository.RoleUsers::getUsers));
		return roles.findAllByOrderByCode().stream()
				.map(role -> view(role, holders.getOrDefault(role.getId(), 0L)))
				.toList();
	}

	public RoleView create(CreateRoleRequest request) {
		lock();
		String code = request.code().trim();
		if (!ROLE_CODE.matcher(code).matches()) {
			throw RoleAdminException.invalid("INVALID_ROLE_CODE",
					"Role code must be ROLE_ then 2-45 capital letters, digits or underscores, e.g. ROLE_TRADER");
		}
		if (roles.findByCode(code).isPresent()) {
			throw RoleAdminException.conflict("ROLE_EXISTS", code + " already exists");
		}
		Role role = new Role(code, request.name().trim(), blankToNull(request.description()),
				knownPermissions(request.permissions()));
		role.setOpenForSignup(request.openForSignup());
		requireSignupSafe(role);
		if (request.defaultForNewUsers()) {
			makeDefault(role);
		}
		roles.save(role);
		return view(role, 0);
	}

	public RoleView update(String code, UpdateRoleRequest request) {
		lock();
		Role role = find(code);
		if (role.getVersion() != request.expectedVersion()) {
			throw RoleAdminException.conflict("ROLE_CHANGED",
					code + " was changed by someone else. Reload it and apply your edit again.");
		}
		if (role.isDefaultForNewUsers() && !request.defaultForNewUsers()) {
			throw RoleAdminException.invalid("DEFAULT_ROLE_REQUIRED",
					"New users need a default role: make another role the default instead.");
		}
		role.setName(request.name().trim());
		role.setDescription(blankToNull(request.description()));
		role.setPermissions(knownPermissions(request.permissions()));
		if (request.openForSignup() != null) {
			role.setOpenForSignup(request.openForSignup());
		}
		requireSignupSafe(role);
		if (request.defaultForNewUsers() && !role.isDefaultForNewUsers()) {
			makeDefault(role);
		}
		roles.flush();
		requireRoleManager();
		return view(role, roles.countActiveUsers(role.getId()));
	}

	public void delete(String code) {
		lock();
		Role role = find(code);
		if (role.isSystemRole()) {
			throw RoleAdminException.conflict("SYSTEM_ROLE", code + " is built in and cannot be deleted.");
		}
		if (role.isDefaultForNewUsers()) {
			throw RoleAdminException.conflict("DEFAULT_ROLE",
					code + " is the default for new users: make another role the default first.");
		}
		long holders = roles.countActiveUsers(role.getId());
		if (holders > 0) {
			throw RoleAdminException.conflict("ROLE_IN_USE",
					code + " is held by " + holders + " user(s): remove it from them first.");
		}
		roles.delete(role); // the database removes it from inactive users too (ON DELETE CASCADE)
	}

	@Transactional(readOnly = true)
	public UserRolesView findUser(String email) {
		return users.findWithRolesByEmail(EmailAddresses.normalize(email))
				.map(RoleAdminService::view)
				.orElseThrow(() -> RoleAdminException.notFound("USER_NOT_FOUND", "No active user with that email."));
	}

	public UserRolesView setUserRoles(long userId, Set<String> codes) {
		lock();
		User user = users.findWithRolesById(userId)
				.orElseThrow(() -> RoleAdminException.notFound("USER_NOT_FOUND", "No active user with id " + userId));
		List<Role> wanted = roles.findByCodeIn(codes);
		if (wanted.size() != codes.size()) {
			Set<String> unknown = new HashSet<>(codes);
			wanted.forEach(role -> unknown.remove(role.getCode()));
			throw RoleAdminException.invalid("UNKNOWN_ROLE", "Unknown role(s): " + String.join(", ", unknown));
		}
		user.getRoles().retainAll(wanted);
		user.getRoles().addAll(wanted);
		users.flush();
		requireRoleManager();
		return view(user);
	}

	// ---------------------------------------------------------------- rules

	private void lock() {
		roles.lockRoleChanges(ROLE_CHANGES_LOCK);
	}

	private Role find(String code) {
		return roles.findByCode(code)
				.orElseThrow(() -> RoleAdminException.notFound("ROLE_NOT_FOUND", "No role " + code));
	}

	private Set<String> knownPermissions(Set<String> requested) {
		Set<String> known = permissions.findAllById(requested).stream()
				.map(Permission::getCode)
				.collect(Collectors.toSet());
		if (known.size() != requested.size()) {
			Set<String> unknown = new HashSet<>(requested);
			unknown.removeAll(known);
			throw RoleAdminException.invalid("UNKNOWN_PERMISSION", "Unknown permission(s): " + String.join(", ", unknown));
		}
		return known;
	}

	/** The partial unique index allows one default: clear the old one first, then set the new one. */
	private void makeDefault(Role role) {
		roles.findByDefaultForNewUsersTrue().ifPresent(previous -> {
			previous.setDefaultForNewUsers(false);
			roles.flush();
		});
		role.setDefaultForNewUsers(true);
	}

	/** Anyone can pick an open role, so it must not carry an admin permission. */
	private static void requireSignupSafe(Role role) {
		if (!role.isOpenForSignup()) {
			return;
		}
		List<String> admin = role.getPermissions().stream().filter(ADMIN_PERMISSIONS::contains).sorted().toList();
		if (!admin.isEmpty()) {
			throw RoleAdminException.invalid("ADMIN_ROLE_NOT_OPEN", role.getCode()
					+ " cannot be offered at sign-up while it holds " + String.join(", ", admin) + ".");
		}
	}

	/** Refuses (and so rolls back) any change after which nobody could manage roles any more. */
	private void requireRoleManager() {
		if (roles.countActiveUsersWith(Scopes.ROLES_MANAGE) == 0) {
			throw RoleAdminException.conflict("LAST_ROLE_MANAGER",
					"After this change nobody could manage roles. Keep " + Scopes.ROLES_MANAGE
							+ " on at least one active user's role.");
		}
	}

	private static RoleView view(Role role, long holders) {
		return new RoleView(role.getCode(), role.getName(), role.getDescription(),
				role.getPermissions().stream().sorted().toList(), role.isSystemRole(), role.isDefaultForNewUsers(),
				role.isOpenForSignup(), holders, role.getVersion());
	}

	private static UserRolesView view(User user) {
		return new UserRolesView(user.getId(), user.getEmail(),
				user.getRoles().stream().map(Role::getCode).sorted().toList());
	}

	private static String blankToNull(String text) {
		return text == null || text.isBlank() ? null : text.trim();
	}
}
