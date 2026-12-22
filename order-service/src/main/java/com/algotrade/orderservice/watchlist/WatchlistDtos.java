package com.algotrade.orderservice.watchlist;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class WatchlistDtos {

	private WatchlistDtos() {}

	/** One list: its number (1 to 5) and its instruments in order. */
	public record WatchlistView(int number, List<String> instruments) {}

	/** All five lists, empty ones too. */
	public record Watchlists(List<WatchlistView> lists, int maxPerList) {}

	public record AddBody(@NotBlank @Size(max = 60) String instrument) {}

	/** The list's instruments in their new order: the same ones, moved. */
	public record OrderBody(@NotNull @Size(max = WatchlistService.MAX_PER_LIST) List<@NotBlank String> instruments) {}
}
