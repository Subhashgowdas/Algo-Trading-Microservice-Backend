package com.algotrade.orderservice.trading.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import com.algotrade.orderservice.alerts.PriceAlertDtos.PriceAlertView;
import com.algotrade.orderservice.alerts.PriceAlertTold;
import com.algotrade.orderservice.config.TradingStreamProperties;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.trading.JournalEvent;
import com.algotrade.orderservice.trading.TradingChange;
import com.algotrade.orderservice.trading.TradingException;
import com.algotrade.security.AuthenticatedUser;

/** The live order updates: who hears of what, on which side, and how many may listen. */
class TradingStreamTest {

	private static final Instant NOW = Instant.parse("2026-12-23T05:00:00Z");
	private static final long USER = 7;

	private final TradingStream stream = new TradingStream(
			new TradingStreamProperties(Duration.ofMinutes(1), Duration.ofSeconds(1), 2),
			Clock.fixed(NOW, ZoneId.of("Asia/Kolkata")));
	private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new TradingStreamController(stream))
			.setCustomArgumentResolvers(new HandlerMethodArgumentResolver() {
				@Override
				public boolean supportsParameter(MethodParameter parameter) {
					return parameter.getParameterType() == AuthenticatedUser.class;
				}

				@Override
				public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer container,
						NativeWebRequest request, WebDataBinderFactory binders) {
					return new AuthenticatedUser(USER, "trader@example.com", Set.of(), Set.of());
				}
			}).build();

	@AfterEach
	void stop() {
		stream.stop();
	}

	private MvcResult open(TradingMode mode) {
		return ModeContext.call(mode, () -> {
			try {
				return mockMvc.perform(get("/api/trading/stream")).andExpect(request().asyncStarted()).andReturn();
			} catch (Exception e) {
				throw new IllegalStateException(e);
			}
		});
	}

	private static String body(MvcResult result) {
		return new String(result.getResponse().getContentAsByteArray());
	}

	private void changed(TradingMode mode, long userId, long planId, JournalEvent type) {
		ModeContext.run(mode, () -> stream.on(new TradingChange(userId, planId, null, type, NOW)));
	}

	private static void await(BooleanSupplier until) throws InterruptedException {
		for (int i = 0; i < 100 && !until.getAsBoolean(); i++) {
			Thread.sleep(50);
		}
		assertThat(until.getAsBoolean()).isTrue();
	}

	@Test
	void aScreenHearsOfItsUsersChangesOnItsOwnSideOnly() throws Exception {
		MvcResult live = open(TradingMode.LIVE);
		await(() -> body(live).contains("event:ready") && body(live).contains("\"mode\":\"LIVE\""));

		changed(TradingMode.PAPER, USER, 41, JournalEvent.ORDER_FILLED);
		changed(TradingMode.LIVE, 8, 42, JournalEvent.ORDER_FILLED);
		changed(TradingMode.LIVE, USER, 43, JournalEvent.ORDER_FILLED);

		await(() -> body(live).contains("event:changes") && body(live).contains("\"type\":\"ORDER_FILLED\""));
		assertThat(body(live)).contains("\"planId\":43")
				.doesNotContain("\"planId\":41").doesNotContain("\"planId\":42");
	}

	@Test
	void aCrossedPriceAlertIsAnEventOfItsOwn() throws Exception {
		MvcResult live = open(TradingMode.LIVE);
		PriceAlertView alert = new PriceAlertView(5, "ZERODHA", "NSE:INFY", new BigDecimal("1500"), false, NOW,
				new BigDecimal("1500.50"), NOW);

		ModeContext.run(TradingMode.PAPER, () -> stream.on(new PriceAlertTold(USER, alert)));
		assertThat(body(live)).doesNotContain("event:alerts");
		ModeContext.run(TradingMode.LIVE, () -> stream.on(new PriceAlertTold(USER, alert)));

		await(() -> body(live).contains("event:alerts") && body(live).contains("\"triggeredPrice\":1500.50"));
		assertThat(body(live)).doesNotContain("event:changes");
	}

	@Test
	void aQuietStreamStillSaysItIsAlive() throws Exception {
		MvcResult result = open(TradingMode.PAPER);

		await(() -> body(result).contains("event:status"));
	}

	@Test
	void aUserHasALimitedNumberOfStreams() throws Exception {
		open(TradingMode.PAPER);
		open(TradingMode.LIVE);

		assertThatThrownBy(() -> stream.open(USER, TradingMode.PAPER))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("STREAM_LIMIT"));
		assertThat(stream.open(8, TradingMode.PAPER)).isNotNull();
	}
}
