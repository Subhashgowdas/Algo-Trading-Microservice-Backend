package com.algotrade.orderservice.workspace;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface WorkspaceDocumentRepository extends JpaRepository<WorkspaceDocument, Long> {

	List<WorkspaceDocument> findByUserIdAndKindOrderByName(long userId, DocumentKind kind);

	Optional<WorkspaceDocument> findByUserIdAndKindAndName(long userId, DocumentKind kind, String name);

	long countByUserIdAndKind(long userId, DocumentKind kind);
}
