package com.algotrade.orderservice.watchlist;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.algotrade.orderservice.instruments.InstrumentKind;

/** Watchlists over HTTP (/api/watchlists). */
public final class WatchlistDtos {

	private WatchlistDtos() {}

	/** One instrument, and what it is: an index has no orders, a stock may have an option chain. */
	public record Item(@NotBlank @Size(max = 70) String instrument, @NotNull InstrumentKind kind) {}

	/**
	 * A group of a list, under its own heading.
	 *
	 * @param name  null: the instruments in no group, shown first without a heading
	 * @param color the heading's colour by name (blue, amber...), or null
	 */
	public record Group(@Size(max = 40) String name, @Pattern(regexp = "[a-z]{3,12}") String color,
			@NotNull List<@Valid @NotNull Item> items) {}

	/**
	 * A list saved whole.
	 *
	 * @param version the version it was read at (null when it is new): a list changed since is not overwritten
	 */
	public record WatchlistBody(@NotBlank @Size(max = 40) String name, Long version,
			@NotNull List<@Valid @NotNull Group> groups) {}

	public record WatchlistView(long id, String name, long version, List<Group> groups) {

		static WatchlistView of(Watchlist list) {
			return new WatchlistView(list.getId(), list.getName(), list.getVersion(), list.getGroups());
		}
	}

	/** How much a user may keep: lists, instruments on one list, and groups on one list. */
	public record Limits(int lists, int instruments, int groups) {}

	/** All the user's lists in their order. */
	public record Watchlists(List<WatchlistView> lists, Limits limits) {}

	/** The lists in their new order: the same ones, moved. */
	public record OrderBody(@NotNull List<@NotNull Long> ids) {}
}
