package com.algotrade.orderservice;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/**
 * Keeps paper, market data and each broker's own code apart:
 * <ul>
 *   <li>A broker's own package (e.g. {@code zerodha}) is reached only through the ports in
 *       {@code broker}: no other package depends on it.</li>
 *   <li>A broker's code depends on neither paper, market data's wiring nor another broker.</li>
 *   <li>The ports ({@code broker}) depend on no broker, no paper and no market data.</li>
 *   <li>Paper and market data depend on no broker's own code.</li>
 *   <li>Outside a broker's package no source names that broker's code ("ZERODHA") or package: a
 *       broker is picked by the account a request names, never wired in by name. This one is read
 *       from the sources, because a {@code static final} String is copied into the class that uses
 *       it and leaves no dependency behind for the class rules to see.</li>
 * </ul>
 */
class BrokerIsolationTest {

	static final String BASE = "com.algotrade.orderservice";
	/** Each live broker's own package. A new broker adds its package here. */
	static final List<String> BROKERS = List.of(BASE + ".zerodha", BASE + ".fyers");
	static final String PORTS = BASE + ".broker..";
	static final String PAPER = BASE + ".paper..";
	static final String MARKET_DATA = BASE + ".marketdata..";
	static final Path ROOT = Path.of("src/main/java/com/algotrade/orderservice");

	static final JavaClasses CLASSES = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
			.importPackages(BASE);

	static String[] brokers() {
		return BROKERS.stream().map(b -> b + "..").toArray(String[]::new);
	}

	@Test
	void everyBrokerPackageIsThere() {
		for (String broker : BROKERS) {
			assertThat(CLASSES.containPackage(broker)).as(broker).isTrue();
		}
	}

	@Test
	void aBrokersOwnCodeIsReachedOnlyThroughThePorts() {
		for (String broker : BROKERS) {
			noClasses().that().resideOutsideOfPackage(broker + "..")
					.should().dependOnClassesThat().resideInAPackage(broker + "..")
					.because("the rest of the service sees a broker only through broker.Broker and its ports")
					.check(CLASSES);
		}
	}

	@Test
	void aBrokersCodeNamesNoPaperAndNoOtherBroker() {
		for (String broker : BROKERS) {
			List<String> others = new ArrayList<>(BROKERS.stream().filter(b -> !b.equals(broker)).map(b -> b + "..")
					.toList());
			others.add(PAPER);
			noClasses().that().resideInAPackage(broker + "..")
					.should().dependOnClassesThat().resideInAnyPackage(others.toArray(String[]::new))
					.check(CLASSES);
		}
	}

	@Test
	void thePortsNameNoBrokerNoPaperAndNoMarketData() {
		List<String> forbidden = new ArrayList<>(List.of(brokers()));
		forbidden.add(PAPER);
		forbidden.add(MARKET_DATA);
		noClasses().that().resideInAPackage(PORTS)
				.should().dependOnClassesThat().resideInAnyPackage(forbidden.toArray(String[]::new))
				.check(CLASSES);
	}

	@Test
	void paperAndMarketDataNameNoBroker() {
		noClasses().that().resideInAnyPackage(PAPER, MARKET_DATA)
				.should().dependOnClassesThat().resideInAnyPackage(brokers())
				.because("paper reads its feed broker's prices through the registry, by code")
				.check(CLASSES);
		noClasses().that().resideInAPackage(MARKET_DATA)
				.should().dependOnClassesThat().resideInAPackage(PAPER)
				.check(CLASSES);
	}

	// ---------------------------------------------------------------- read from the sources

	record Source(String pkg, Path path, String code) {}

	static List<Source> sources() {
		assertThat(ROOT).as("run from the order-service folder").isDirectory();
		try (Stream<Path> files = Files.walk(ROOT)) {
			return files.filter(p -> p.toString().endsWith(".java")).map(BrokerIsolationTest::source).toList();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static Source source(Path path) {
		try {
			String text = Files.readString(path);
			String rel = ROOT.relativize(path.getParent()).toString().replace('\\', '/').replace('/', '.');
			String code = text.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
			return new Source(rel.isEmpty() ? BASE : BASE + "." + rel, path, code);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	@Test
	void noSourceOutsideABrokerNamesThatBrokersCodeOrPackage() {
		List<Source> sources = sources();
		List<String> found = new ArrayList<>();
		for (String broker : BROKERS) {
			String code = broker.substring(broker.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT);
			Pattern literal = Pattern.compile("\"" + Pattern.quote(code) + "\"", Pattern.CASE_INSENSITIVE);
			Pattern named = Pattern.compile("\\b" + Pattern.quote(broker) + "\\.[A-Za-z]");
			for (Source s : sources) {
				if (s.pkg().equals(broker) || s.pkg().startsWith(broker + ".")) {
					continue;
				}
				Matcher m = literal.matcher(s.code());
				if (m.find()) {
					found.add(s.path() + " names " + m.group());
				}
				if (named.matcher(s.code()).find()) {
					found.add(s.path() + " names " + broker);
				}
			}
		}
		assertThat(found).isEmpty();
	}
}
