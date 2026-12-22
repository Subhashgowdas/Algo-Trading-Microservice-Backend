package com.algotrade.orderservice.broker.zerodha;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.ListedInstrument;
import com.algotrade.orderservice.support.WireMocks;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;

/** Kite's instrument list from a simulated Kite: the file as Kite sends it, and every way it goes wrong. */
class ZerodhaInstrumentsTest {

	static final String CSV = """
			instrument_token,exchange_token,tradingsymbol,name,last_price,expiry,strike,tick_size,lot_size,instrument_type,segment,exchange
			408065,1594,INFY,"INFOSYS",0,,,0.05,1,EQ,NSE,NSE
			519937,2031,M&M,"MAHINDRA & MAHINDRA",0,,,0.05,1,EQ,NSE,NSE
			12601602,49225,NIFTY26DEC24000CE,"NIFTY",0,2026-12-31,24000,0.05,75,CE,NFO-OPT,NFO
			256265,1001,NIFTY 50,"NIFTY 50",0,,0,0.0,0,EQ,INDICES,NSE
			1,2,"ODD,NAME","A ""QUOTED"" CO",0,,,0.01,1,EQ,BSE,BSE
			""";

	static WireMockServer kite;

	Optional<KiteSession> session = Optional.of(new KiteSession("kite_api_key", "kite_access_token"));
	List<Long> forgotten = new ArrayList<>();
	ZerodhaInstruments instruments;

	@BeforeAll
	static void start() {
		kite = new WireMockServer(wireMockConfig().dynamicPort());
		kite.start();
		WireMocks.warmUp(kite);
	}

	@AfterAll
	static void stop() {
		kite.stop();
	}

	@BeforeEach
	void setUp() {
		kite.resetAll();
		KiteSessions sessions = new KiteSessions() {
			@Override
			public Optional<KiteSession> find(long userId) {
				return session;
			}

			@Override
			public void forget(long userId) {
				forgotten.add(userId);
			}
		};
		instruments = new ZerodhaInstruments(new ZerodhaProperties(true, URI.create(kite.baseUrl()), "CNC", "-1",
				Duration.ofSeconds(1), Duration.ofSeconds(2)), sessions);
	}

	@Test
	void theGzippedListIsReadWithTheUsersLogin() throws IOException {
		kite.stubFor(get(urlPathEqualTo("/instruments")).willReturn(aResponse().withStatus(200)
				.withHeader("Content-Type", "text/csv").withBody(gzip(CSV))));

		List<ListedInstrument> rows = instruments.download(7);

		assertThat(rows).extracting(ListedInstrument::instrument)
				.containsExactly("NSE:INFY", "NSE:M&M", "NFO:NIFTY26DEC24000CE"); // index and odd symbol left out
		ListedInstrument option = rows.get(2);
		assertThat(option.name()).isEqualTo("NIFTY");
		assertThat(option.expiry()).isEqualTo(LocalDate.of(2026, 12, 31));
		assertThat(option.strike()).isEqualByComparingTo("24000");
		assertThat(option.lotSize()).isEqualTo(75);
		assertThat(option.tickSize()).isEqualByComparingTo("0.05");
		assertThat(option.brokerToken()).isEqualTo(12601602L);
		assertThat(rows.get(0).strike()).isNull();
		kite.verify(getRequestedFor(urlPathEqualTo("/instruments"))
				.withHeader("Authorization", equalTo("token kite_api_key:kite_access_token"))
				.withHeader("X-Kite-Version", equalTo("3")));
	}

	@Test
	void aPlainListReadsToo() {
		kite.stubFor(get(urlPathEqualTo("/instruments")).willReturn(aResponse().withStatus(200).withBody(CSV)));

		assertThat(instruments.download(7)).hasSize(3);
	}

	@Test
	void withoutALoginTodayNothingIsAsked() {
		session = Optional.empty();

		assertThatThrownBy(() -> instruments.download(7)).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(Reason.NOT_LOGGED_IN));
		assertThat(kite.findAll(getRequestedFor(urlPathEqualTo("/instruments")))).isEmpty();
	}

	@Test
	void anExpiredLoginIsForgotten() {
		kite.stubFor(get(urlPathEqualTo("/instruments")).willReturn(aResponse().withStatus(403)
				.withHeader("Content-Type", "application/json")
				.withBody("{\"status\":\"error\",\"message\":\"Incorrect `api_key` or `access_token`.\",\"error_type\":\"TokenException\"}")));

		assertThatThrownBy(() -> instruments.download(7)).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(Reason.NOT_LOGGED_IN));
		assertThat(forgotten).containsExactly(7L);
	}

	@Test
	void aFileThatIsNotTheListIsUnavailable() {
		kite.stubFor(get(urlPathEqualTo("/instruments")).willReturn(aResponse().withStatus(200).withBody("<html>maintenance</html>")));

		assertThatThrownBy(() -> instruments.download(7)).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));
	}

	@Test
	void aCutOffDownloadIsUnavailable() {
		kite.stubFor(get(urlPathEqualTo("/instruments")).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

		assertThatThrownBy(() -> instruments.download(7)).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));
	}

	@Test
	void tooManyRequestsIsUnavailable() {
		kite.stubFor(get(urlPathEqualTo("/instruments")).willReturn(aResponse().withStatus(429)
				.withBody("{\"status\":\"error\",\"message\":\"Too many requests\",\"error_type\":\"NetworkException\"}")));

		assertThatThrownBy(() -> instruments.download(7)).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e).hasMessageContaining("too many requests"));
	}

	// ---------------------------------------------------------------- the CSV itself

	@Test
	void quotedFieldsKeepTheirCommasAndQuotes() {
		assertThat(KiteInstrumentCsv.fields("1,\"A, B\",\"say \"\"hi\"\"\",,x"))
				.containsExactly("1", "A, B", "say \"hi\"", "", "x");
	}

	@Test
	void columnsAreFoundByName() throws IOException {
		String reordered = """
				exchange,tradingsymbol,instrument_token,name,expiry,strike,tick_size,lot_size,instrument_type,segment,extra
				NSE,TCS,2953217,"TATA CONSULTANCY",,,0.05,1,EQ,NSE,whatever
				""";
		var parsed = KiteInstrumentCsv.parse(new StringReader(reordered));

		assertThat(parsed.rows()).singleElement().satisfies(r -> {
			assertThat(r.instrument()).isEqualTo("NSE:TCS");
			assertThat(r.name()).isEqualTo("TATA CONSULTANCY");
			assertThat(r.tickSize()).isEqualTo(new BigDecimal("0.05"));
		});
	}

	@Test
	void unreadableRowsAreLeftOutAndCounted() throws IOException {
		String csv = CSV + "x,y,BAD,\"B\",0,not-a-date,,0.05,1,FUT,NFO-FUT,NFO\n";
		var parsed = KiteInstrumentCsv.parse(new StringReader(csv));

		assertThat(parsed.rows()).hasSize(3);
		assertThat(parsed.skipped()).isEqualTo(3);
	}

	@Test
	void aFileWithoutTheColumnsIsRefused() {
		assertThatThrownBy(() -> KiteInstrumentCsv.parse(new StringReader("a,b,c\n1,2,3\n")))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("instrument_token");
	}

	static byte[] gzip(String text) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (GZIPOutputStream zip = new GZIPOutputStream(out)) {
			zip.write(text.getBytes(StandardCharsets.UTF_8));
		}
		return out.toByteArray();
	}
}
