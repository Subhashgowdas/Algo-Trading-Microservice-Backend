package com.algotrade.authservice.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.authservice.dto.RoleAdminDtos.CreateRoleRequest;
import com.algotrade.authservice.dto.RoleAdminDtos.PermissionView;
import com.algotrade.authservice.dto.RoleAdminDtos.RoleView;
import com.algotrade.authservice.dto.RoleAdminDtos.SetUserRolesRequest;
import com.algotrade.authservice.dto.RoleAdminDtos.UpdateRoleRequest;
import com.algotrade.authservice.dto.RoleAdminDtos.UserRolesView;
import com.algotrade.authservice.service.access.RoleAdminService;

import jakarta.validation.Valid;

/**
 * Roles, permissions and role assignment. Every endpoint needs scope {@code roles:manage}
 * (AuthSecurityConfig); the rules are in {@link RoleAdminService}.
 */
@RestController
@RequestMapping("/api/admin")
public class RoleAdminController {

	private final RoleAdminService service;

	public RoleAdminController(RoleAdminService service) {
		this.service = service;
	}

	/** Permissions a role can grant. New ones come with a release, not from this API. */
	@GetMapping("/permissions")
	public List<PermissionView> permissions() {
		return service.permissions();
	}

	@GetMapping("/roles")
	public List<RoleView> roles() {
		return service.roles();
	}

	@PostMapping("/roles")
	public ResponseEntity<RoleView> create(@Valid @RequestBody CreateRoleRequest request) {
		return ResponseEntity.status(HttpStatus.CREATED).body(service.create(request));
	}

	@PutMapping("/roles/{code}")
	public RoleView update(@PathVariable String code, @Valid @RequestBody UpdateRoleRequest request) {
		return service.update(code, request);
	}

	@DeleteMapping("/roles/{code}")
	public ResponseEntity<Void> delete(@PathVariable String code) {
		service.delete(code);
		return ResponseEntity.noContent().build();
	}

	/** Exact email match: the screen assigns roles to one user at a time. */
	@GetMapping("/users")
	public UserRolesView findUser(@RequestParam String email) {
		return service.findUser(email);
	}

	/** Replaces the user's roles. */
	@PutMapping("/users/{userId}/roles")
	public UserRolesView setRoles(@PathVariable long userId, @Valid @RequestBody SetUserRolesRequest request) {
		return service.setUserRoles(userId, request.roles());
	}
}
