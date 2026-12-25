package com.algotrade.orderservice.mode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ModeContextTest {

	@Test
	void nothingIsBoundOutsideACall() {
		assertThat(ModeContext.current()).isEmpty();
		assertThatThrownBy(ModeContext::require).isInstanceOf(IllegalStateException.class);
	}

	@Test
	void aCallRunsOnItsSideAndLeavesNothingBehind() {
		assertThat(ModeContext.call(TradingMode.PAPER, ModeContext::require)).isEqualTo(TradingMode.PAPER);
		assertThat(ModeContext.call(TradingMode.LIVE, () -> ModeContext.key(5))).isEqualTo("LIVE:5");
		assertThat(ModeContext.current()).isEmpty();
	}

	@Test
	void theSameSideAgainIsFine() {
		String key = ModeContext.call(TradingMode.PAPER, () -> ModeContext.call(TradingMode.PAPER, () -> ModeContext.key(5)));

		assertThat(key).isEqualTo("PAPER:5");
	}

	@Test
	void theOtherSideFromInsideOneIsRefused() {
		assertThatThrownBy(() -> ModeContext.run(TradingMode.PAPER, () -> ModeContext.run(TradingMode.LIVE, () -> {})))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("Refused to mix trading modes");
		assertThatThrownBy(() -> ModeContext.run(TradingMode.LIVE, () -> ModeContext.run(TradingMode.PAPER, () -> {})))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void aBrokerCodeBelongsToOneSide() {
		assertThat(TradingMode.of("PAPER")).isEqualTo(TradingMode.PAPER);
		assertThat(TradingMode.of(" paper ")).isEqualTo(TradingMode.PAPER);
		assertThat(TradingMode.of("ZERODHA")).isEqualTo(TradingMode.LIVE);
		assertThat(TradingMode.PAPER.schema()).isEqualTo("paper");
		assertThat(TradingMode.LIVE.schema()).isEqualTo("live");
	}
}
