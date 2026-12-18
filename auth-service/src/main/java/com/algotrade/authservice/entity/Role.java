package com.algotrade.authservice.entity;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A named set of permissions. Admins create and change roles on the Roles screen; the code
 * ({@code ROLE_TRADER}) never changes once created, because tokens and logs carry it.
 */
@Entity
@Table(name = "roles")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Role {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, unique = true, length = 50, updatable = false)
	private String code;

	@Setter
	@Column(nullable = false, length = 100)
	private String name;

	@Setter
	@Column(length = 500)
	private String description;

	/** Shipped with the product (ROLE_USER, ROLE_TRADER, ROLE_ADMIN): cannot be deleted. */
	@Column(name = "system_role", nullable = false, updatable = false)
	private boolean systemRole;

	@Setter
	@Column(name = "default_for_new_users", nullable = false)
	private boolean defaultForNewUsers;

	/** Offered on the sign-up page. Never true for a role with admin permissions (RoleAdminService). */
	@Setter
	@Column(name = "open_for_signup", nullable = false)
	private boolean openForSignup;

	/** Permission codes (rows of the permissions table). */
	@ElementCollection
	@CollectionTable(name = "role_permissions", joinColumns = @JoinColumn(name = "role_id"))
	@Column(name = "permission_code", length = 50, nullable = false)
	private Set<String> permissions = new HashSet<>();

	@Version
	private long version;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	public Role(String code, String name, String description, Set<String> permissions) {
		this.code = code;
		this.name = name;
		this.description = description;
		this.permissions = new HashSet<>(permissions);
	}

	/** Replaces the permissions in place (Hibernate then writes only the difference). */
	public void setPermissions(Set<String> permissions) {
		this.permissions.retainAll(permissions);
		this.permissions.addAll(permissions);
	}

	@PrePersist
	void onCreate() {
		createdAt = Instant.now();
		updatedAt = createdAt;
	}

	@PreUpdate
	void onUpdate() {
		updatedAt = Instant.now();
	}
}
