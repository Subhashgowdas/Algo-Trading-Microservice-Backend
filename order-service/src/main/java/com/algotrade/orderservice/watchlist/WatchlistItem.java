package com.algotrade.orderservice.watchlist;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** One instrument on one of a user's watchlists (1 to 5), at its place in the list. */
@Entity
@Table(schema = "public", name = "watchlist_items")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class WatchlistItem {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(name = "list_no", nullable = false)
	private short listNo;

	@Column(nullable = false, length = 60)
	private String instrument;

	@Column(nullable = false)
	private int position;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	WatchlistItem(long userId, int listNo, String instrument, int position, Instant createdAt) {
		this.userId = userId;
		this.listNo = (short) listNo;
		this.instrument = instrument;
		this.position = position;
		this.createdAt = createdAt;
	}

	void moveTo(int position) {
		this.position = position;
	}
}
