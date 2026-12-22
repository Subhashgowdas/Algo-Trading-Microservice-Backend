package com.algotrade.orderservice.basket;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface BasketRepository extends JpaRepository<Basket, Long> {

	List<Basket> findByUserIdOrderByName(long userId);

	Optional<Basket> findByIdAndUserId(long id, long userId);

	long countByUserId(long userId);
}
