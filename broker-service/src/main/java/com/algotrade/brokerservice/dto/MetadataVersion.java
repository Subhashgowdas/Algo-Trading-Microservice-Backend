package com.algotrade.brokerservice.dto;

import com.algotrade.brokerservice.entity.EntityStatus;

/** A broker's published metadata version and status: what the once-a-minute check compares. */
public record MetadataVersion(String brokerCode, long version, EntityStatus status) {
}
