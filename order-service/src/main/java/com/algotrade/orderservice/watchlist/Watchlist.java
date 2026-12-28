package com.algotrade.orderservice.watchlist;

import java.time.Instant;
import java.util.List;

import org.hibernate.annotations.ColumnTransformer;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import com.algotrade.orderservice.watchlist.WatchlistDtos.Group;

/** One of a user's watchlists: its name, its place among them, and its instruments in groups. */
@Entity
@Table(schema = "public", name = "watchlists")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Watchlist {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(nullable = false, length = 40)
	private String name;

	/** 0 first. */
	@Column(nullable = false)
	private int position;

	@Convert(converter = GroupsJson.class)
	@Column(nullable = false, columnDefinition = "jsonb")
	@ColumnTransformer(write = "?::jsonb")
	private List<Group> groups;

	@Version
	private long version;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	Watchlist(long userId, String name, int position, List<Group> groups, Instant now) {
		this.userId = userId;
		this.name = name;
		this.position = position;
		this.groups = groups;
		this.createdAt = now;
		this.updatedAt = now;
	}

	void save(String name, List<Group> groups, Instant now) {
		this.name = name;
		this.groups = groups;
		this.updatedAt = now;
	}

	void moveTo(int position) {
		this.position = position;
	}
}
