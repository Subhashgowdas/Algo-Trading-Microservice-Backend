package com.algotrade.orderservice.contracts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalMatchers.or;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.discipline.Contract;
import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;
import com.algotrade.orderservice.instruments.InstrumentService;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.orderservice.trading.TradingException;

/** Multipliers and freeze limits over in-memory tables: lookup by the list's underlying, never guessed. */
class ContractSpecsTest {

	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-23T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
	private final ContractMultiplierRepository multipliers = mock(ContractMultiplierRepository.class);
	private final FreezeLimitRepository freezes = mock(FreezeLimitRepository.class);
	private final InstrumentService store = mock(InstrumentService.class);
	private final BrokerRegistry brokers = TestBrokers.registry(TestBrokers.paper("ZERODHA"));
	private final List<ContractMultiplier> mRows = new ArrayList<>();
	private final List<FreezeLimit> fRows = new ArrayList<>();
	private final AtomicLong ids = new AtomicLong();
	private ContractSpecs specs;

	@BeforeEach
	void setUp() {
		when(store.find(anyString(), anyString(), anyString())).thenReturn(Optional.empty());
		listed("MCX", "CRUDEOIL26JANFUT", "CRUDEOIL");
		listed("NFO", "NIFTY26D3124100CE", "NIFTY");
		listed("NFO", "RELIANCE26DECFUT", "RELIANCE");
		when(multipliers.save(any())).thenAnswer(c -> saved(mRows, c.getArgument(0)));
		when(freezes.save(any())).thenAnswer(c -> saved(fRows, c.getArgument(0)));
		when(multipliers.findAll()).thenAnswer(c -> List.copyOf(mRows));
		when(freezes.findAll()).thenAnswer(c -> List.copyOf(fRows));
		when(multipliers.findByBrokerCodeOrderByEffectiveFromDescIdDesc(anyString())).thenAnswer(c -> mRows.stream()
				.sorted(Comparator.comparing(ContractMultiplier::getEffectiveFrom).reversed()).toList());
		when(freezes.findByBrokerCodeOrderByEffectiveFromDescIdDesc(anyString())).thenAnswer(c -> fRows.stream()
				.sorted(Comparator.comparing(FreezeLimit::getEffectiveFrom).reversed()).toList());
		specs = new ContractSpecs(multipliers, freezes, store, brokers, clock);
	}

	private void listed(String exchange, String symbol, String name) {
		when(store.find(or(eq("ZERODHA"), eq("PAPER")), eq(exchange), eq(symbol))).thenReturn(Optional.of(new InstrumentView(
				exchange + ":" + symbol, exchange, symbol, name, "FUT", exchange + "-FUT", null, null, new BigDecimal("0.05"), 1)));
	}

	private <T> T saved(List<T> table, T row) {
		ReflectionTestUtils.setField(row, "id", ids.incrementAndGet());
		table.add(row);
		return row;
	}

	@Test
	void sharesAndNseDerivativesAreUnitsOfOne() {
		assertThat(specs.contract(1, "ZERODHA", "NSE:INFY")).isEqualTo(Contract.PLAIN);
		assertThat(specs.contract(1, "PAPER", "NFO:NIFTY26D3124100CE")).isEqualTo(Contract.PLAIN);
	}

	@Test
	void anMcxContractNeedsItsMultiplierAndTakesTheNewest() {
		Contract none = specs.contract(1, "ZERODHA", "MCX:CRUDEOIL26JANFUT");
		assertThat(none.problem()).isEqualTo("Zerodha does not say how many units one CRUDEOIL contract on MCX"
				+ " is, so its risk and value cannot be worked out. An admin adds it under Contracts.");
		assertThat(specs.contract(1, "ZERODHA", "MCX:NOTLISTED26JANFUT").problem()).contains("not on Zerodha's instrument list");

		specs.addMultiplier(1, new ContractSpecs.MultiplierRequest("zerodha", "mcx", "crudeoil", new BigDecimal("100"),
				null, "Kite positions"));
		assertThat(specs.contract(1, "ZERODHA", "MCX:CRUDEOIL26JANFUT").multiplier()).isEqualByComparingTo("100");
		assertThat(specs.contract(1, "PAPER", "mcx:CRUDEOIL26JANFUT").multiplier()).as("paper uses its price broker's").isEqualByComparingTo("100");

		var later = specs.addMultiplier(1, new ContractSpecs.MultiplierRequest("ZERODHA", "MCX", "CRUDEOIL",
				new BigDecimal("10"), clock.instant().plusSeconds(3600), null));
		assertThat(later.inForce()).isFalse();
		assertThat(specs.contract(1, "ZERODHA", "MCX:CRUDEOIL26JANFUT").multiplier()).isEqualByComparingTo("100");
		clock.advance(java.time.Duration.ofHours(2));
		assertThat(specs.contract(1, "ZERODHA", "MCX:CRUDEOIL26JANFUT").multiplier()).isEqualByComparingTo("10");
		assertThat(specs.list("ZERODHA").multipliers()).extracting(ContractSpecs.MultiplierView::inForce)
				.containsExactly(true, false);
	}

	@Test
	void paperGoesByTheBrokerItsTraderIsLoggedInToAndNeverStopsAtASizeAnotherOneSays() {
		specs = new ContractSpecs(multipliers, freezes, store, TestBrokers.registry(
				TestBrokers.paper("ZERODHA,FYERS", user -> user == 2 ? List.of("FYERS", "ZERODHA") : List.of("ZERODHA", "FYERS"))),
				clock);
		specs.addMultiplier(1, new ContractSpecs.MultiplierRequest("FYERS", "MCX", "CRUDEOIL", new BigDecimal("100"), null, null));
		assertThat(specs.contract(2, "PAPER", "MCX:CRUDEOIL26JANFUT").multiplier()).isEqualByComparingTo("100");
		assertThat(specs.contract(1, "PAPER", "MCX:CRUDEOIL26JANFUT").multiplier()).as("the exchange's size, whoever says it")
				.isEqualByComparingTo("100");
		assertThat(specs.contract(2, "ZERODHA", "MCX:CRUDEOIL26JANFUT").problem()).as("a live account: only its own broker")
				.startsWith("Zerodha does not say");
	}

	@Test
	void aSizeNobodyKeepsIsTheOneOnTheBrokersList() {
		when(store.find(eq("PAPER"), eq("MCX"), eq("GOLDM27FEBFUT"))).thenReturn(Optional.of(new InstrumentView(
				"MCX:GOLDM27FEBFUT", "MCX", "GOLDM27FEBFUT", "GOLDM", "FUT", "MCX-FUT", null, null, BigDecimal.ONE, 1, null, null,
				null, null, null, BigDecimal.TEN, null)));
		assertThat(specs.contract(1, "PAPER", "MCX:GOLDM27FEBFUT").multiplier()).isEqualByComparingTo("10");
	}

	@Test
	void theUnderlyingsOwnFreezeLimitBeatsTheExchangeWide() {
		specs.addFreezeLimit(1, new ContractSpecs.FreezeLimitRequest("ZERODHA", "NFO", "*", 5000, null, null));
		specs.addFreezeLimit(1, new ContractSpecs.FreezeLimitRequest("ZERODHA", "NFO", "NIFTY", 1800, null, "NSE circular"));

		Contract nifty = specs.contract(1, "ZERODHA", "NFO:NIFTY26D3124100CE");
		assertThat(nifty.freezeQuantity()).isEqualTo(1800);
		assertThat(nifty.freezeOf()).isEqualTo("NIFTY on NFO");
		Contract reliance = specs.contract(1, "ZERODHA", "NFO:RELIANCE26DECFUT");
		assertThat(reliance.freezeQuantity()).isEqualTo(5000);
		assertThat(reliance.freezeOf()).isEqualTo("every contract on NFO");
		assertThat(specs.contract(1, "ZERODHA", "NSE:INFY").freezeQuantity()).isNull();
	}

	@Test
	void changesAreCheckedAndNeverBackdated() {
		assertThatThrownBy(() -> specs.addMultiplier(1, new ContractSpecs.MultiplierRequest("ZERODHA", "NSE", "INFY",
				BigDecimal.TEN, null, null))).hasFieldOrPropertyWithValue("code", "CONTRACT_INVALID");
		assertThatThrownBy(() -> specs.addMultiplier(1, new ContractSpecs.MultiplierRequest("PAPER", "MCX", "GOLDM",
				BigDecimal.TEN, null, null))).hasFieldOrPropertyWithValue("code", "CONTRACT_INVALID");
		assertThatThrownBy(() -> specs.addMultiplier(1, new ContractSpecs.MultiplierRequest("ZERODHA", "MCX", "GOLDM",
				BigDecimal.ZERO, null, null))).hasFieldOrPropertyWithValue("code", "CONTRACT_INVALID");
		assertThatThrownBy(() -> specs.addMultiplier(1, new ContractSpecs.MultiplierRequest("ZERODHA", "MCX", "*",
				BigDecimal.TEN, null, null))).hasFieldOrPropertyWithValue("code", "CONTRACT_INVALID");
		assertThatThrownBy(() -> specs.addFreezeLimit(1, new ContractSpecs.FreezeLimitRequest("ZERODHA", "NFO", "NIFTY",
				1800, clock.instant().minusSeconds(3600), null))).isInstanceOf(TradingException.class)
				.hasFieldOrPropertyWithValue("code", "CONTRACT_BACKDATED");
		assertThatThrownBy(() -> specs.addFreezeLimit(1, new ContractSpecs.FreezeLimitRequest("ZERODHA", "NFO", "NIFTY",
				0, null, null))).hasFieldOrPropertyWithValue("code", "CONTRACT_INVALID");
	}
}
