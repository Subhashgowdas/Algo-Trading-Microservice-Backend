package com.algotrade.marketdata.nse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.market.Participants;
import com.algotrade.marketdata.market.Participants.Side;
import com.algotrade.marketdata.market.Participants.Who;

/** The file as NSE published it for 24 December 2026. */
class NseParticipantSourceTest {

	private static final String FILE = """
			""Participant wise Open Interest (no. of contracts) in Equity Derivatives as on Dec 24, 2026"",,,,,,,,,,,,,,
			Client Type,Future Index Long,Future Index Short,Future Stock Long,Future Stock Short       ,Option Index Call Long,Option Index Put Long,Option Index Call Short,Option Index Put Short,Option Stock Call Long,Option Stock Put Long,Option Stock Call Short,Option Stock Put Short,Total Long Contracts      ,Total Short Contracts
			Client,189079,67198,3405545,263908,4196964,2613512,3986836,3260115,2605393,808858,1315263,1019931,13819351,9913252
			DII,41099,27557,383510,4585658,8699,48075,2202,1779,34617,45758,557660,34198,561758,5209054
			FII,49073,160330,3547480,2827113,657258,890439,870802,509030,285404,418697,517080,297268,5848350,5181622
			Pro,34061,58227,864915,524771,1165220,996427,1168301,777529,1198374,1170251,1733785,1092167,5429248,5354780
			TOTAL,313312,313312,8201450,8201450,6028141,4548453,6028141,4548453,4123788,2443564,4123788,2443564,25658708,25658708
			""";

	private final NseArchive archive = mock(NseArchive.class);
	private final NseParticipantSource source = new NseParticipantSource(archive, "oi_{day}.csv");

	@Test
	void readsWhoHoldsWhat() {
		when(archive.find("oi_24122026.csv")).thenReturn(Optional.of(FILE));
		Participants day = source.of(LocalDate.of(2026, 12, 24)).orElseThrow();
		assertThat(day.rows()).extracting(Participants.Row::who).containsExactly(Who.CLIENT, Who.DII, Who.FII, Who.PRO);
		Participants.Row fii = day.rows().get(2);
		assertThat(fii.indexFutures()).isEqualTo(new Side(49_073, 160_330));
		assertThat(fii.stockFutures()).isEqualTo(new Side(3_547_480, 2_827_113));
		assertThat(fii.indexCalls()).isEqualTo(new Side(657_258, 870_802));
		assertThat(fii.indexPuts()).isEqualTo(new Side(890_439, 509_030));
	}

	@Test
	void aDayWithoutAFileHasNone() {
		when(archive.find("oi_25122026.csv")).thenReturn(Optional.empty());
		assertThat(source.of(LocalDate.of(2026, 12, 25))).isEmpty();
	}
}
