package com.algotrade.orderservice;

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

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Keeps paper and each broker's code apart, read straight from the sources (no extra library):
 * <ul>
 *   <li>A broker's own code ({@code broker/<name>}, e.g. {@code broker/zerodha}) is reached only
 *       through the broker-neutral interfaces in {@code broker}: no other package names it.</li>
 *   <li>A broker's code never names paper, nor another broker's code.</li>
 *   <li>The broker-neutral package names neither paper nor any broker's own code.</li>
 *   <li>Outside a broker's own code, no code names that broker's code as a string ("ZERODHA"): a
 *       broker is picked by the account a request names, never wired in by name.</li>
 * </ul>
 */
class BrokerIsolationStructureTest {

	static final String BASE = "com.algotrade.orderservice";
	static final Path ROOT = Path.of("src/main/java/com/algotrade/orderservice");

	record Source(String pkg, Path path, String text, String code) {}

	static List<Source> sources;
	static List<String> brokerPackages;

	@BeforeAll
	static void read() throws IOException {
		assertThat(ROOT).as("run from the order-service folder").isDirectory();
		try (Stream<Path> files = Files.walk(ROOT)) {
			sources = files.filter(p -> p.toString().endsWith(".java")).map(BrokerIsolationStructureTest::source)
					.toList();
		}
		try (Stream<Path> dirs = Files.list(ROOT.resolve("broker"))) {
			brokerPackages = dirs.filter(Files::isDirectory).map(d -> BASE + ".broker." + d.getFileName()).toList();
		}
		assertThat(brokerPackages).as("broker implementations found").contains(BASE + ".broker.zerodha");
	}

	private static Source source(Path path) {
		try {
			String text = Files.readString(path);
			String rel = ROOT.relativize(path.getParent()).toString().replace('\\', '/').replace('/', '.');
			return new Source(rel.isEmpty() ? BASE : BASE + "." + rel, path, text, withoutComments(text));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static String withoutComments(String text) {
		return text.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
	}

	private static boolean inside(Source s, String pkg) {
		return s.pkg().equals(pkg) || s.pkg().startsWith(pkg + ".");
	}

	private static boolean names(Source s, String pkg) {
		return Pattern.compile("\\b" + Pattern.quote(pkg) + "\\.[A-Za-z]").matcher(s.code()).find();
	}

	@Test
	void aBrokersOwnCodeIsReachedOnlyThroughTheNeutralInterfaces() {
		List<String> found = new ArrayList<>();
		for (String broker : brokerPackages) {
			for (Source s : sources) {
				if (!inside(s, broker) && names(s, broker)) {
					found.add(s.path() + " names " + broker);
				}
			}
		}
		assertThat(found).isEmpty();
	}

	@Test
	void aBrokersCodeNeverNamesPaper() {
		List<String> found = new ArrayList<>();
		for (Source s : sources) {
			if (brokerPackages.stream().anyMatch(b -> inside(s, b)) && names(s, BASE + ".paper")) {
				found.add(s.path() + " names paper");
			}
		}
		assertThat(found).isEmpty();
	}

	@Test
	void theNeutralBrokerPackageNamesNoBrokerAndNoPaper() {
		List<String> found = new ArrayList<>();
		for (Source s : sources) {
			if (s.pkg().equals(BASE + ".broker")) {
				if (names(s, BASE + ".paper")) {
					found.add(s.path() + " names paper");
				}
				brokerPackages.stream().filter(b -> names(s, b)).forEach(b -> found.add(s.path() + " names " + b));
			}
		}
		assertThat(found).isEmpty();
	}

	@Test
	void noCodeOutsideABrokerNamesThatBrokersCode() {
		List<String> found = new ArrayList<>();
		for (String broker : brokerPackages) {
			String code = broker.substring(broker.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT);
			Pattern literal = Pattern.compile("\"" + Pattern.quote(code) + "\"", Pattern.CASE_INSENSITIVE);
			for (Source s : sources) {
				Matcher m = literal.matcher(s.code());
				if (!inside(s, broker) && m.find()) {
					found.add(s.path() + " names " + m.group());
				}
			}
		}
		assertThat(found).isEmpty();
	}
}
