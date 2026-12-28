package com.algotrade.orderservice.workspace;

import java.time.Instant;

import org.hibernate.annotations.ColumnTransformer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** Something a screen keeps for a user (a layout, a chart's drawings), as the screen wrote it. */
@Entity
@Table(schema = "public", name = "workspace_documents")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class WorkspaceDocument {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private DocumentKind kind;

	@Column(nullable = false, length = 80)
	private String name;

	@Column(nullable = false, columnDefinition = "jsonb")
	@ColumnTransformer(write = "?::jsonb")
	private String body;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	WorkspaceDocument(long userId, DocumentKind kind, String name) {
		this.userId = userId;
		this.kind = kind;
		this.name = name;
	}

	void write(String body, Instant now) {
		this.body = body;
		this.updatedAt = now;
	}
}
