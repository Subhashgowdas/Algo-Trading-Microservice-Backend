package com.algotrade.broker_service.admin;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.broker_service.admin.AdminDtos.BrokerListItem;
import com.algotrade.broker_service.admin.AdminDtos.BrokerMetadataView;
import com.algotrade.broker_service.admin.AdminDtos.HistoryEntry;
import com.algotrade.broker_service.admin.AdminDtos.HistoryItem;
import com.algotrade.broker_service.admin.AdminDtos.PublishRequest;
import com.algotrade.broker_service.admin.AdminDtos.RepublishRequest;
import com.algotrade.broker_service.admin.AdminDtos.ValidationResult;
import com.algotrade.broker_service.service.BrokerExecutionContext;

import jakarta.validation.Valid;

/**
 * Broker catalogue administration: needs scope {@code broker:admin} (ROLE_ADMIN), see BrokerSecurityConfig.
 * Drafts live in the admin's browser; nothing changes until a publish.
 */
@RestController
@RequestMapping("/api/v1/admin/brokers")
public class BrokerAdminController {

	private final BrokerMetadataAdminService admin;

	public BrokerAdminController(BrokerMetadataAdminService admin) {
		this.admin = admin;
	}

	/** Every broker, active or not. */
	@GetMapping
	public List<BrokerListItem> list() {
		return admin.list();
	}

	@GetMapping("/{broker}")
	public BrokerMetadataView get(@PathVariable String broker) {
		return admin.get(broker);
	}

	/** Checks a draft without saving anything. */
	@PostMapping("/validate")
	public ValidationResult validate(@RequestBody BrokerMetadataDocument document) {
		return admin.validate(document);
	}

	/** Publishes a draft as the next version (or creates the broker, with expectedVersion 0). */
	@PostMapping("/{broker}/publish")
	public BrokerMetadataView publish(@PathVariable String broker, @Valid @RequestBody PublishRequest request) {
		return admin.publish(broker, request.document(), request.expectedVersion(), request.note(),
				BrokerExecutionContext.currentUserId());
	}

	@GetMapping("/{broker}/history")
	public List<HistoryItem> history(@PathVariable String broker) {
		return admin.history(broker);
	}

	@GetMapping("/{broker}/history/{version}")
	public HistoryEntry historyEntry(@PathVariable String broker, @PathVariable long version) {
		return admin.historyEntry(broker, version);
	}

	/** Rollback: publishes an earlier version again, as a new version. */
	@PostMapping("/{broker}/history/{version}/republish")
	public BrokerMetadataView republish(@PathVariable String broker, @PathVariable long version,
			@Valid @RequestBody RepublishRequest request) {
		return admin.republish(broker, version, request.expectedVersion(), request.note(),
				BrokerExecutionContext.currentUserId());
	}
}
