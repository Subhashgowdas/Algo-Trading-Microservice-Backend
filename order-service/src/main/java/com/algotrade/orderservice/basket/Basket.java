package com.algotrade.orderservice.basket;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** A trader's saved basket: plans for one broker, checked for margin together and placed in order. */
@Entity
@Table(name = "baskets")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Basket {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(nullable = false, length = 60)
	private String name;

	@Column(name = "broker_code", nullable = false, length = 30)
	private String brokerCode;

	@OneToMany(mappedBy = "basket", cascade = CascadeType.ALL, orphanRemoval = true)
	@OrderBy("position")
	private List<BasketItem> items = new ArrayList<>();

	@Version
	private long version;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	public static Basket create(long userId, String name, String brokerCode, Instant now) {
		Basket basket = new Basket();
		basket.userId = userId;
		basket.name = name;
		basket.brokerCode = brokerCode;
		basket.createdAt = now;
		basket.updatedAt = now;
		return basket;
	}

	public void rename(String name, String brokerCode, Instant now) {
		this.name = name;
		this.brokerCode = brokerCode;
		this.updatedAt = now;
	}

	/**
	 * The items become {@code requests}, in that order. An item given with its id keeps its row (and
	 * the plan it placed); ids not given are removed.
	 */
	public void replaceItems(List<Long> ids, List<BasketDtos.ItemBody> requests, Instant now) {
		List<BasketItem> next = new ArrayList<>();
		for (int i = 0; i < requests.size(); i++) {
			Long id = ids.get(i);
			BasketItem kept = id == null ? null
					: items.stream().filter(item -> id.equals(item.getId())).findFirst().orElse(null);
			if (kept == null) {
				kept = new BasketItem(this);
			}
			kept.set(i, requests.get(i));
			next.add(kept);
		}
		items.retainAll(next);
		for (BasketItem item : next) {
			if (!items.contains(item)) {
				items.add(item);
			}
		}
		items.sort(java.util.Comparator.comparingInt(BasketItem::getPosition));
		updatedAt = now;
	}

	public void touched(Instant now) {
		updatedAt = now;
	}
}
