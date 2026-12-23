package com.algotrade.orderservice.contracts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.orderservice.discipline.Contract;
import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;
import com.algotrade.orderservice.instruments.InstrumentStore;
import com.algotrade.orderservice.paper.PaperPrices;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.trading.TradingException;

/** Multipliers and freeze limits over in-memory tables: lookup by the list's underlying, never guessed. */
class ContractSpecsTest {

	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-23T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
	private final ContractMultiplierRepository multipliers = mock(ContractMultiplierRepository.class);
	private final FreezeLimitRepository freezes = mock(FreezeLimitRepository.class);
	private final InstrumentStore store = mock(InstrumentStore.class);
	private final PaperPrices paper = mock(PaperPrices.class);
	private final List<ContractMultiplier> mRows = new ArrayList<>();
	private final List<FreezeLimit> fRows = new ArrayList<>();
	private final AtomicLong ids = new AtomicLong();
	private ContractSpecs specs;

	@BeforeEach
	void setUp() {
		when(paper.feedCode()).thenReturn("ZERODHA");
		when(store.find(anyString(), anyString(), anyString())).thenReturn(Optional.empty());
		listed("MCX", "CRUDEOIL26JANFUT", "CRUDEOIL");
		listed("NFO", "NIFTY26D3124100CE", "NIFTY");
		listed("NFO", "RELIANCE26DECFUT", "RELIANCE");
		when(multipliers.save(any())).thenAnswer(c -> saved(mRows, c.getArgument(0)));
		when(freezes.save(any())).thenAnswer(c -> saved(fRows, c.getArgument(0)));
		when(multipliers.findByBrokerCodeAndExchangeAndUnderlyingAndEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(
				anyString(), anyString(), anyString(), any())).thenAnswer(c -> mRows.stream()
						.filter(m -> m.getBrokerCode().equals(c.getArgument(0)) && m.getExchange().equals(c.getArgument(1))
								&& m.getUnderlying().equals(c.getArgument(2))
								&& !m.getEffectiveFrom().isAfter(c.getArgument(3)))
						.sorted(Comparator.comparing(ContractMultiplier::getEffectiveFrom).reversed()).toList());
		when(freezes.findByBrokerCodeAndExchangeAndUnderlyingInAndEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(
				anyString(), anyString(), any(), any())).thenAnswer(c -> {
					Collection<?> keys = c.getArgument(2);
					return fRows.stream().filter(f -> f.getBrokerCode().equals(c.getArgument(0))
							&& f.getExchange().equals(c.getArgument(1)) && keys.contains(f.getUnderlying())
							&& !f.getEffectiveFrom().isAfter(c.getArgument(3)))
							.sorted(Comparator.comparing(FreezeLimit::getEffectiveFrom).reversed()).toList();
				});
		when(multipliers.findByBrokerCodeOrderByEffectiveFromDescIdDesc(anyString())).thenAnswer(c -> mRows.stream()
				.sorted(Comparator.comparing(ContractMultiplier::getEffectiveFrom).reversed()).toList());
		when(freezes.findByBrokerCodeOrderByEffectiveFromDescIdDesc(anyString())).thenAnswer(c -> fRows.stream()
				.sorted(Comparator.comparing(FreezeLimit::getEffectiveFrom).reversed()).toList());
		specs = new ContractSpecs(multipliers, freezes, store, paper, clock);
	}

	private void listed(String exchange, String symbol, String name) {
		when(store.find(eq("ZERODHA"), eq(exchange), eq(symbol))).thenReturn(Optional.of(new InstrumentView(
				exchange + ":" + symbol, exchange, symbol, name, "FUT", exchange + "-FUT", null, null, new BigDecimal("0.05"), 1)));
	}

	private <T> T saved(List<T> table, T row) {
		ReflectionTestUtils.setField(row, "id", ids.incrementAndGet());
		table.add(row);
		return row;
	}

	@Test
	void sharesAndNseDerivativesAreUnitsOfOne() {
		assertThat(specs.contract("ZERODHA", "NSE:INFY")).isEqualTo(Contract.PLAIN);
		assertThat(specs.contract("PAPER", "NFO:NIFTY26D3124100CE")).isEqualTo(Contract.PLAIN);
	}

	@Test
	void anMcxContractNeedsItsMultiplierAndTakesTheNewest() {
		Contract none = specs.contract("ZERODHA", "MCX:CRUDEOIL26JANFUT");
		assertThat(none.problem()).contains("No contract multiplier for CRUDEOIL on MCX");
		assertThat(specs.contract("ZERODHA", "MCX:NOTLISTED26JANFUT").problem()).contains("not on ZERODHA's instrument list");

		specs.addMultiplier(1, new ContractSpecs.MultiplierRequest("zerodha", "mcx", "crudeoil", new BigDecimal("100"),
				null, "Kite positions"));
		assertThat(specs.contract("ZERODHA", "MCX:CRUDEOIL26JANFUT").multiplier()).isEqualByComparingTo("100");
		assertThat(specs.contract("PAPER", "mcx:CRUDEOIL26JANFUT").multiplier()).isEqualByComparingTo("100");

		var later = specs.addMultiplier(1, new ContractSpecs.MultiplierRequest("ZERODHA", "MCX", "CRUDEOIL",
				new BigDecimal("10"), clock.instant().plusSeconds(3600), null));
		assertThat(later.inForce()).isFalse();
		assertThat(specs.contract("ZERODHA", "MCX:CRUDEOIL26JANFUT").multiplier()).isEqualByComparingTo("100");
		clock.advance(java.time.Duration.ofHours(2));
		assertThat(specs.contract("ZERODHA", "MCX:CRUDEOIL26JANFUT").multiplier()).isEqualByComparingTo("10");
		assertThat(specs.list("ZERODHA").multipliers()).extracting(ContractSpecs.MultiplierView::inForce)
				.containsExactly(true, false);
	}

	@Test
	void theUnderlyingsOwnFreezeLimitBeatsTheExchangeWide() {
		specs.addFreezeLimit(1, new ContractSpecs.FreezeLimitRequest("ZERODHA", "NFO", "*", 5000, null, null));
		specs.addFreezeLimit(1, new ContractSpecs.FreezeLimitRequest("ZERODHA", "NFO", "NIFTY", 1800, null, "NSE circular"));

		Contract nifty = specs.contract("ZERODHA", "NFO:NIFTY26D3124100CE");
		assertThat(nifty.freezeQuantity()).isEqualTo(1800);
		assertThat(nifty.freezeOf()).isEqualTo("NIFTY on NFO");
		Contract reliance = specs.contract("ZERODHA", "NFO:RELIANCE26DECFUT");
		assertThat(reliance.freezeQuantity()).isEqualTo(5000);
		assertThat(reliance.freezeOf()).isEqualTo("every contract on NFO");
		assertThat(specs.contract("ZERODHA", "NSE:INFY").freezeQuantity()).isNull();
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
