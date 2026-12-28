package com.algotrade.marketdata.port;

import java.time.LocalDate;
import java.util.Optional;

import com.algotrade.marketdata.market.Participants;

/** Where the end-of-day positions by kind of participant come from (NSE's archive). */
public interface ParticipantSource {

	/** Empty: the exchange has none for that day (a holiday, or not published yet). @throws RuntimeException when it cannot be read */
	Optional<Participants> of(LocalDate day);
}
