package com.algotrade.marketdata.options;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

/** The binary search finds the same strike as a scan of the whole list. */
class NearestStrikeTest {

	private static final List<BigDecimal> STRIKES = List.of(bd("24000"), bd("24050"), bd("24100"), bd("24150"));

	@Test
	void anExactStrikeIsItself() {
		assertThat(OptionChainService.nearest(STRIKES, bd("24100.00"))).isEqualTo(2);
	}

	@Test
	void betweenTwoTheNearerWinsAndHalfwayTheLower() {
		assertThat(OptionChainService.nearest(STRIKES, bd("24060"))).isEqualTo(1);
		assertThat(OptionChainService.nearest(STRIKES, bd("24090"))).isEqualTo(2);
		assertThat(OptionChainService.nearest(STRIKES, bd("24075"))).isEqualTo(1);
	}

	@Test
	void outsideTheListIsItsEnd() {
		assertThat(OptionChainService.nearest(STRIKES, bd("100"))).isZero();
		assertThat(OptionChainService.nearest(STRIKES, bd("99999"))).isEqualTo(3);
	}

	@Test
	void matchesAFullScan() {
		Random random = new Random(7);
		for (int round = 0; round < 500; round++) {
			TreeSet<BigDecimal> set = new TreeSet<>();
			int size = 1 + random.nextInt(40);
			while (set.size() < size) {
				set.add(BigDecimal.valueOf(random.nextInt(2000), 1));
			}
			List<BigDecimal> sorted = List.copyOf(set);
			BigDecimal value = BigDecimal.valueOf(random.nextInt(2200) - 100, 1);
			assertThat(OptionChainService.nearest(sorted, value)).as("%s in %s", value, sorted)
					.isEqualTo(scan(sorted, value));
		}
	}

	/** The old linear search: the first strike with the smallest gap. */
	private static int scan(List<BigDecimal> sorted, BigDecimal value) {
		int best = 0;
		BigDecimal gap = null;
		for (int i = 0; i < sorted.size(); i++) {
			BigDecimal g = sorted.get(i).subtract(value).abs();
			if (gap == null || g.compareTo(gap) < 0) {
				gap = g;
				best = i;
			}
		}
		return best;
	}

	private static BigDecimal bd(String value) {
		return new BigDecimal(value);
	}
}
