package com.algotrade.marketdata.port;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.instruments.InstrumentList;
import com.algotrade.marketdata.instruments.ListState;

/**
 * The broker's instrument list that every read is made against: names, tokens, option chains and
 * search. Loaded with a reader's own broker login, once a day; a failed load keeps the previous list.
 * Methods that take a user load the list first when it is missing or old (with that user's login).
 */
public interface InstrumentCatalog {

	/** The list, loading it now (and waiting) when there is none or it is old. */
	InstrumentList ensure(long userId);

	/** The list as loaded, without loading. */
	Optional<InstrumentList> loaded();

	/** @throws com.algotrade.marketdata.broker.MarketDataException NOT_FOUND when the list has no {@code name} */
	Instrument require(long userId, String name);

	Optional<Instrument> byToken(long token);

	/** Underlyings with options on {@code exchange}, A to Z. */
	List<String> underlyings(long userId, String exchange);

	/** Expiries from today on, nearest first. */
	List<LocalDate> expiries(long userId, String exchange, String underlying);

	/** The expiry's calls and puts, by strike then CE before PE. */
	List<Instrument> options(long userId, String exchange, String underlying, LocalDate expiry);

	/** The future of {@code underlying} on {@code exchange} expiring on or after {@code from}. */
	Optional<Instrument> nearestFuture(long userId, String exchange, String underlying, LocalDate from);

	// ---------------------------------------------------------------- without waiting for a load

	/** Where the list stands now. */
	ListState state();

	/** Where the list stands, starting a load in the background (with the user's login) when it is old. */
	ListState state(long userId);

	/** "Load now": a load in the background, unless one is running or the list is a few minutes old. */
	ListState refresh(long userId);

	/** Matches on the list as it is (an old one answers while the new one loads in the background). */
	List<Instrument> search(long userId, InstrumentList.Query query);

	/** {@code name} on the list as it is, expired or not; never loads. */
	Optional<Instrument> listed(String name);
}
