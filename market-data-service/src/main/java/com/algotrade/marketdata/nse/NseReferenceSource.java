package com.algotrade.marketdata.nse;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.csv.CsvTable;
import com.algotrade.marketdata.port.ReferenceSource;
import com.algotrade.marketdata.reference.ReferenceLists;
import com.algotrade.marketdata.reference.ReferenceLists.Group;

/**
 * NSE's public lists (nsearchives.nseindia.com, one small CSV each): its ETFs, the industry of each company
 * in the Nifty Total Market index, and the members of the indices named in the settings. An index whose file
 * cannot be read is left out; without the ETFs and the industries the load fails.
 */
public class NseReferenceSource implements ReferenceSource {

	private static final Logger log = LoggerFactory.getLogger(NseReferenceSource.class);
	private static final String SYMBOL = "Symbol";
	private static final String INDUSTRY = "Industry";

	private final MarketDataProperties.Reference settings;
	private final NseArchive archive;

	public NseReferenceSource(NseArchive archive, MarketDataProperties.Reference settings) {
		this.archive = archive;
		this.settings = settings;
	}

	@Override
	public ReferenceLists load(Instant now) {
		Set<String> etfs = symbols(read(settings.etfs(), SYMBOL));
		CsvTable companies = read(settings.sectors(), SYMBOL, INDUSTRY);
		Map<String, String> sectors = new HashMap<>();
		for (int i = 0; i < companies.size(); i++) {
			sectors.put(companies.get(i, SYMBOL), companies.get(i, INDUSTRY));
		}
		List<Group> groups = new ArrayList<>();
		for (MarketDataProperties.Reference.GroupFile file : settings.groups()) {
			try {
				groups.add(new Group(file.code(), file.name(), symbols(read(file.path(), SYMBOL))));
			} catch (IllegalStateException | IllegalArgumentException e) {
				log.warn("NSE's list {} left out: {}", file.name(), e.getMessage());
			}
		}
		return new ReferenceLists(now, etfs, Map.copyOf(sectors), List.copyOf(groups));
	}

	private static Set<String> symbols(CsvTable table) {
		Set<String> symbols = new LinkedHashSet<>();
		for (int i = 0; i < table.size(); i++) {
			symbols.add(table.get(i, SYMBOL));
		}
		return Set.copyOf(symbols);
	}

	private CsvTable read(String path, String... columns) {
		return new CsvTable(archive.read(path), columns);
	}
}
