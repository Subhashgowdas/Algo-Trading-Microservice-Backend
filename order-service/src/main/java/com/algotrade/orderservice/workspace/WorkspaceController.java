package com.algotrade.orderservice.workspace;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.workspace.WorkspaceService.DocumentView;
import com.algotrade.security.AuthenticatedUser;

import tools.jackson.databind.JsonNode;

/**
 * The user's own saved screens: {@code preferences}, {@code layouts}, {@code chart-templates} and
 * {@code drawings}, each a named JSON object. Needs {@code broker:read}, as the screens do.
 */
@RestController
@RequestMapping("/api/workspace/{kind}")
public class WorkspaceController {

	private final WorkspaceService workspace;

	public WorkspaceController(WorkspaceService workspace) {
		this.workspace = workspace;
	}

	@GetMapping
	public List<DocumentView> list(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable String kind) {
		return workspace.list(user.userId(), kind);
	}

	/** 204 when nothing was saved under the name yet. */
	@GetMapping("/{name}")
	public ResponseEntity<DocumentView> get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable String kind,
			@PathVariable String name) {
		return workspace.find(user.userId(), kind, name).map(ResponseEntity::ok)
				.orElseGet(() -> ResponseEntity.noContent().build());
	}

	@PutMapping("/{name}")
	public DocumentView save(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable String kind,
			@PathVariable String name, @RequestBody JsonNode body) {
		return workspace.save(user.userId(), kind, name, body);
	}

	@DeleteMapping("/{name}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable String kind,
			@PathVariable String name) {
		workspace.delete(user.userId(), kind, name);
	}
}
