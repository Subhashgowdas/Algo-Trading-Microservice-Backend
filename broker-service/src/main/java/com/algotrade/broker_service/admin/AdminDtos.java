package com.algotrade.broker_service.admin;

import java.time.Instant;
import java.util.List;

import com.algotrade.broker_service.entity.EntityStatus;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** Request and response bodies of the broker metadata admin API. */
public final class AdminDtos {

	private AdminDtos() {}

	/** One row of the broker list. */
	public record BrokerListItem(String brokerCode, String displayName, EntityStatus status, long version,
			Instant updatedAt) {
	}

	/** The live document of one broker, with the version an edit must be based on. */
	public record BrokerMetadataView(BrokerMetadataDocument document, long version, Instant updatedAt) {
	}

	/** One problem found by validation; {@code path} points into the document, e.g. {@code endpoints.orders.place.method}. */
	public record Problem(String path, String message) {
	}

	public record ValidationResult(boolean valid, List<Problem> problems) {

		public static ValidationResult of(List<Problem> problems) {
			return new ValidationResult(problems.isEmpty(), List.copyOf(problems));
		}
	}

	/**
	 * @param expectedVersion the version the edit started from (0 for a new broker); the publish is
	 *                        refused if someone published in between
	 * @param note            why: shown in the history
	 */
	public record PublishRequest(@NotNull @Valid BrokerMetadataDocument document,
			@PositiveOrZero long expectedVersion, @NotBlank @Size(max = 500) String note) {
	}

	/** Republish an earlier version (rollback); the result is a new version. */
	public record RepublishRequest(@PositiveOrZero long expectedVersion, @NotBlank @Size(max = 500) String note) {
	}

	public record HistoryItem(long version, String note, long publishedBy, Instant publishedAt) {
	}

	public record HistoryEntry(HistoryItem item, BrokerMetadataDocument document) {
	}
}
