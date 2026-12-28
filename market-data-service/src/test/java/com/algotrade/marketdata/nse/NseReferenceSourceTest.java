package com.algotrade.marketdata.nse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.config.MarketDataProperties.Reference.GroupFile;
import com.algotrade.marketdata.reference.ReferenceLists;

/** NSE's files as they are published, read from a simulated archive. */
class NseReferenceSourceTest {

	static final Instant NOW = Instant.parse("2026-12-26T05:00:00Z");
	final Map<String, String> files = new ConcurrentHashMap<>(Map.of(
			"/content/etfs.csv", "Symbol,Underlying Asset,SecurityName\nNIFTYBEES,Nifty 50,NIPINDETFNIFTYBEES\nGOLDBEES,Gold,GOLD\n",
			"/content/sectors.csv", "Company Name,Industry,Symbol,Series,ISIN Code\n"
					+ "Infosys Ltd.,Information Technology,INFY,EQ,INE009A01021\n"
					+ "\"Axis Bank, Ltd.\",Financial Services,AXISBANK,EQ,INE238A01034\n",
			"/content/bank.csv", "Company Name,Industry,Symbol,Series,ISIN Code\nAxis Bank Ltd.,Financial Services,AXISBANK,EQ,X\n"));
	HttpServer server;

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", exchange -> {
			String body = files.get(exchange.getRequestURI().getPath());
			byte[] bytes = (body == null ? "gone" : body).getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(body == null ? 404 : 200, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
		server.start();
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	ReferenceLists load() {
		MarketDataProperties.Reference settings = new MarketDataProperties.Reference(true,
				"http://localhost:" + server.getAddress().getPort() + "/content", "test", Duration.ofHours(24),
				Duration.ofMinutes(30), Duration.ofSeconds(5), "etfs.csv", "sectors.csv",
				List.of(new GroupFile("BANK_NIFTY", "Bank Nifty", "bank.csv"), new GroupFile("GONE", "Gone", "gone.csv")));
		return new NseReferenceSource(new NseArchive(settings), settings).load(NOW);
	}

	@Test
	void etfsSectorsAndTheMembersOfEachIndex() {
		ReferenceLists lists = load();

		assertThat(lists.loadedAt()).isEqualTo(NOW);
		assertThat(lists.etfs()).containsExactlyInAnyOrder("NIFTYBEES", "GOLDBEES");
		assertThat(lists.sectors()).containsEntry("INFY", "Information Technology").containsEntry("AXISBANK", "Financial Services");
		assertThat(lists.groups()).as("the list that is gone is left out").singleElement().satisfies(g -> {
			assertThat(g.code()).isEqualTo("BANK_NIFTY");
			assertThat(g.symbols()).containsExactly("AXISBANK");
		});
	}

	@Test
	void aFileThatIsNotTheListFailsTheLoad() {
		files.put("/content/sectors.csv", "<html>Access denied</html>");
		assertThatThrownBy(this::load).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Symbol");
		files.remove("/content/etfs.csv");
		assertThatThrownBy(this::load).isInstanceOf(IllegalStateException.class).hasMessageContaining("404");
	}
}
