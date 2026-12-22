package com.algotrade.orderservice.watchlist;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface WatchlistItemRepository extends JpaRepository<WatchlistItem, Long> {

	List<WatchlistItem> findByUserIdOrderByListNoAscPositionAsc(long userId);

	List<WatchlistItem> findByUserIdAndListNoOrderByPositionAsc(long userId, short listNo);

	Optional<WatchlistItem> findByUserIdAndListNoAndInstrument(long userId, short listNo, String instrument);
}
