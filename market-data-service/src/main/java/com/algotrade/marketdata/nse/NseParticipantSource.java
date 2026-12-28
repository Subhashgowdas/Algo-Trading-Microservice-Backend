package com.algotrade.marketdata.nse;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.algotrade.marketdata.csv.CsvTable;
import com.algotrade.marketdata.market.Participants;
import com.algotrade.marketdata.market.Participants.Row;
import com.algotrade.marketdata.market.Participants.Side;
import com.algotrade.marketdata.market.Participants.Who;
import com.algotrade.marketdata.port.ParticipantSource;

/** NSE's "Participant wise Open Interest" of a day: a line with the title, then the table. */
public class NseParticipantSource implements ParticipantSource {

	private static final DateTimeFormatter IN_NAME = DateTimeFormatter.ofPattern("ddMMyyyy");
	private static final String WHO = "Client Type";
	private static final Map<String, Who> NAMES = Map.of("Client", Who.CLIENT, "DII", Who.DII, "FII", Who.FII, "Pro", Who.PRO);

	private final NseArchive archive;
	private final String path;

	/** @param path with {day} where the day goes, as 24122026 */
	public NseParticipantSource(NseArchive archive, String path) {
		this.archive = archive;
		this.path = path;
	}

	@Override
	public Optional<Participants> of(LocalDate day) {
		return archive.find(path.replace("{day}", IN_NAME.format(day))).map(file -> new Participants(day, rows(file)));
	}

	private static List<Row> rows(String file) {
		CsvTable table = new CsvTable(file.substring(file.indexOf('\n') + 1), WHO);
		List<Row> rows = new ArrayList<>();
		for (int i = 0; i < table.size(); i++) {
			Who who = NAMES.get(table.get(i, WHO));
			if (who != null) {
				rows.add(new Row(who, side(table, i, "Future Index"), side(table, i, "Future Stock"),
						side(table, i, "Option Index Call"), side(table, i, "Option Index Put")));
			}
		}
		return rows;
	}

	private static Side side(CsvTable table, int row, String what) {
		return new Side(Long.parseLong(table.get(row, what + " Long")), Long.parseLong(table.get(row, what + " Short")));
	}
}
