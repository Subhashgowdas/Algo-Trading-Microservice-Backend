package com.algotrade.broker_service.entity;

/** Lifecycle of a row. Stored as text; the SQL scripts check the same values. */
public enum EntityStatus {
	ACTIVE,
	INACTIVE,
	DELETED,
	BLOCKED
}
