package com.algotrade.authservice.entity;

import org.hibernate.annotations.Immutable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Something a service checks, carried in the token as a scope ({@code broker:trade}). Read-only
 * here: a permission does nothing until code checks it, so new ones come with a release (a row in
 * a migration), never from the admin screen.
 */
@Entity
@Table(name = "permissions")
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Permission {

	@Id
	@Column(length = 50)
	private String code;

	@Column(nullable = false, length = 255)
	private String description;
}
