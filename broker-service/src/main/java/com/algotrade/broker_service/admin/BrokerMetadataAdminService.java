package com.algotrade.broker_service.admin;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.algotrade.broker_service.admin.AdminDtos.BrokerListItem;
import com.algotrade.broker_service.admin.AdminDtos.BrokerMetadataView;
import com.algotrade.broker_service.admin.AdminDtos.HistoryEntry;
import com.algotrade.broker_service.admin.AdminDtos.HistoryItem;
import com.algotrade.broker_service.admin.AdminDtos.Problem;
import com.algotrade.broker_service.admin.AdminDtos.ValidationResult;
import com.algotrade.broker_service.entity.BrokerMetadata;
import com.algotrade.broker_service.entity.BrokerMetadataHistory;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.broker_service.repository.BrokerMetadataHistoryRepository;
import com.algotrade.broker_service.repository.BrokerMetadataRepository;
import com.algotrade.broker_service.service.BrokerCatalogService;
import com.algotrade.broker_service.service.BrokerRegistryService;

import tools.jackson.databind.ObjectMapper;

/**
 * Broker metadata changes: draft (in the admin's browser), validate, publish, with a history row
 * per published version and rollback by republishing an old one.
 * <p>
 * A publish locks the broker's row, checks the version the admin started from, saves, writes the
 * history row, and only after the commit refreshes the caches here and on every instance.
 */
@Service
public class BrokerMetadataAdminService {

	private static final Logger log = LoggerFactory.getLogger(BrokerMetadataAdminService.class);

	private final BrokerMetadataRepository metadata;
	private final BrokerMetadataHistoryRepository history;
	private final BrokerRegistryService registry;
	private final ObjectMapper json;
	private final Clock clock = Clock.systemUTC();

	public BrokerMetadataAdminService(BrokerMetadataRepository metadata, BrokerMetadataHistoryRepository history,
			BrokerRegistryService registry, ObjectMapper json) {
		this.metadata = metadata;
		this.history = history;
		this.registry = registry;
		this.json = json;
	}

	@Transactional(readOnly = true)
	public List<BrokerListItem> list() {
		return metadata.findAllByOrderByBrokerCode().stream()
				.map(m -> new BrokerListItem(m.getBrokerCode(), m.getDisplayName(), m.getStatus(), m.getVersion(),
						m.getUpdatedAt()))
				.toList();
	}

	@Transactional(readOnly = true)
	public BrokerMetadataView get(String brokerCode) {
		BrokerMetadata row = require(BrokerCatalogService.normalizeBrokerCode(brokerCode));
		return new BrokerMetadataView(BrokerMetadataDocument.of(row), row.getVersion(), row.getUpdatedAt());
	}

	public ValidationResult validate(BrokerMetadataDocument document) {
		return ValidationResult.of(BrokerMetadataValidator.validate(document));
	}

	/**
	 * Publishes a new version: creates the broker when {@code expectedVersion} is 0 and it does not
	 * exist yet.
	 *
	 * @throws BrokerException VALIDATION_ERROR (invalid document, or code differs from the URL),
	 *                         CONFLICT (someone published since {@code expectedVersion})
	 */
	@Transactional
	public BrokerMetadataView publish(String brokerCode, BrokerMetadataDocument document, long expectedVersion,
			String note, long adminUserId) {
		String code = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		if (document.brokerCode() == null || !code.equals(document.brokerCode().trim())) {
			throw new BrokerException(ErrorCode.VALIDATION_ERROR, "brokerCode in the document must be " + code);
		}
		List<Problem> problems = BrokerMetadataValidator.validate(document);
		if (!problems.isEmpty()) {
			Problem first = problems.getFirst();
			throw BrokerException.builder(ErrorCode.VALIDATION_ERROR,
					"Not publishable: " + first.path() + ": " + first.message()
							+ (problems.size() > 1 ? " (and " + (problems.size() - 1) + " more; run validate)" : ""))
					.brokerCode(code).build();
		}

		BrokerMetadata row = metadata.findForUpdate(code).orElse(null);
		long currentVersion = row == null ? 0 : row.getVersion();
		if (currentVersion != expectedVersion) {
			throw BrokerException.builder(ErrorCode.CONFLICT, "Broker " + code + " is at version " + currentVersion
					+ ", not " + expectedVersion + ": someone published meanwhile. Reload, reapply your change, publish again.")
					.brokerCode(code).build();
		}
		if (row == null) {
			row = new BrokerMetadata();
			row.setBrokerCode(code);
		}
		document.applyTo(row);
		row.setVersion(currentVersion + 1);
		row = metadata.saveAndFlush(row);

		Instant now = clock.instant();
		BrokerMetadataDocument published = BrokerMetadataDocument.of(row);
		history.save(new BrokerMetadataHistory(code, row.getVersion(), json.valueToTree(published), note.trim(),
				adminUserId, now));

		refreshCachesAfterCommit(code);
		log.info("Broker metadata published: broker={}, version={}, by user={}", code, row.getVersion(), adminUserId);
		return new BrokerMetadataView(published, row.getVersion(), row.getUpdatedAt());
	}

	/** Rollback: publishes the document of an earlier version as a new version. */
	@Transactional
	public BrokerMetadataView republish(String brokerCode, long version, long expectedVersion, String note,
			long adminUserId) {
		String code = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		BrokerMetadataDocument old = historyEntry(code, version).document();
		return publish(code, old, expectedVersion, note, adminUserId);
	}

	@Transactional(readOnly = true)
	public List<HistoryItem> history(String brokerCode) {
		String code = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		return history.findByBrokerCodeOrderByVersionDesc(code).stream().map(BrokerMetadataAdminService::item).toList();
	}

	@Transactional(readOnly = true)
	public HistoryEntry historyEntry(String brokerCode, long version) {
		String code = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		BrokerMetadataHistory row = history.findByBrokerCodeAndVersion(code, version).orElseThrow(() ->
				BrokerException.builder(ErrorCode.NOT_FOUND, "No version " + version + " of " + code).brokerCode(code).build());
		return new HistoryEntry(item(row), json.treeToValue(row.getSnapshot(), BrokerMetadataDocument.class));
	}

	private static HistoryItem item(BrokerMetadataHistory row) {
		return new HistoryItem(row.getVersion(), row.getNote(), row.getPublishedBy(), row.getPublishedAt());
	}

	private BrokerMetadata require(String code) {
		return metadata.findByBrokerCode(code).orElseThrow(() ->
				BrokerException.builder(ErrorCode.BROKER_NOT_FOUND, "Unknown broker: " + code).brokerCode(code).build());
	}

	private void refreshCachesAfterCommit(String code) {
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				try {
					registry.published(code);
				} catch (RuntimeException ex) {
					// Published in the database; the once-a-minute version check finishes the refresh.
					log.warn("Cache refresh after publishing {} failed; the version check will retry", code, ex);
				}
			}
		});
	}
}
