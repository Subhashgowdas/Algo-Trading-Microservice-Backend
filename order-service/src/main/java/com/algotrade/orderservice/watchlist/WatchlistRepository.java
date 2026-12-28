package com.algotrade.orderservice.watchlist;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface WatchlistRepository extends JpaRepository<Watchlist, Long> {

	List<Watchlist> findByUserIdOrderByPositionAscIdAsc(long userId);

	Optional<Watchlist> findByIdAndUserId(long id, long userId);
}
