package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.FreezeHandling;
import com.algotrade.orderservice.broker.model.BasketMargin;
import com.algotrade.orderservice.broker.model.BrokerHolding;
import com.algotrade.orderservice.broker.model.BrokerPosition;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.broker.model.MarginOrder;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.PriceRead;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SettlementPrice;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.broker.port.BrokerAccount;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.broker.port.BrokerRules;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperPriceBook.PaperPrice;
import com.algotrade.orderservice.trading.OrderType;

/**
 * Paper as a broker like any other: {@link PaperExchange} for orders, the paper account for money,
 * {@link PaperPrices} for prices. Its profile says it is simulated and trades on the feed broker's
 * prices ({@code app.paper.price-feed}); nothing outside asks whether a broker is paper.
 */
@Configuration(proxyBeanMethods = false)
public class PaperBroker {

	/** Paper takes as many orders as it is given; this only keeps the rate gate honest. */
	static final int ORDERS_PER_SECOND = 100;
	/** The same limit as the strictest broker, so paper practice matches live. */
	static final int MAX_MODIFICATIONS = 25;

	/** What paper simulates: regular orders valid for the day; a product changes nothing on paper. */
	public static BrokerProfile profile(PaperProperties properties) {
		return profile(properties, properties.feedCode());
	}

	private static BrokerProfile profile(PaperProperties properties, String ratesBroker) {
		return new BrokerProfile(PaperExchange.CODE, true, ratesBroker,
				EnumSet.allOf(OrderType.class), EnumSet.of(Variety.REGULAR),
				EnumSet.allOf(Product.class), EnumSet.of(Validity.DAY), MAX_MODIFICATIONS, ORDERS_PER_SECOND,
				FreezeHandling.REFUSE, properties.squareOff());
	}

	@Bean
	Broker paper(PaperProperties properties, PaperExchange exchange, PaperPrices prices, PaperMargins margins,
			PaperAccounts accounts, PaperMarket market, TransactionTemplate transactions, Environment environment) {
		return create(profile(properties, ratesBroker(properties, environment)), exchange, prices, margins, accounts,
				transactions).toBuilder().market(market).build();
	}

	/** Before a trader has logged in, paper goes by the first feed broker that is switched on here; with none on, by the first. */
	private static String ratesBroker(PaperProperties properties, Environment environment) {
		return properties.feedCodes().stream()
				.filter(code -> environment.getProperty("app.brokers." + code.toLowerCase(Locale.ROOT) + ".enabled",
						Boolean.class, false))
				.findFirst().orElse(properties.feedCode());
	}

	public static Broker create(PaperProperties properties, PaperExchange exchange, PaperPrices prices,
			PaperMargins margins, PaperAccounts accounts, TransactionTemplate transactions) {
		return create(profile(properties), exchange, prices, margins, accounts, transactions);
	}

	private static Broker create(BrokerProfile profile, PaperExchange exchange, PaperPrices prices, PaperMargins margins,
			PaperAccounts accounts, TransactionTemplate transactions) {
		return Broker.builder(profile)
				.orders(exchange)
				.conversion(exchange)
				.rules(RULES)
				.account(new Account(accounts, margins, transactions))
				.prices(new Prices(prices))
				.build();
	}

	/** Only what the exchanges themselves ask: products. */
	private static final BrokerRules RULES = new BrokerRules() {
		@Override
		public Optional<String> refusal(String instrument, OrderType type, OrderOptions options) {
			return Exchange.ofInstrument(instrument).flatMap(options.product()::refusalOn);
		}

		@Override
		public Product defaultProduct(String instrument) {
			return Product.overnight(Exchange.ofInstrument(instrument).map(Exchange::isEquity).orElse(true));
		}
	};

	/**
	 * The paper account's cash; paper's positions are AlgoTrade's own plans, so the broker holds none. An
	 * order's margin is the feed broker's ({@link PaperMargins}).
	 */
	private record Account(PaperAccounts accounts, PaperMargins margins, TransactionTemplate transactions)
			implements BrokerAccount {

		@Override
		public BigDecimal availableFunds(long userId, String instrument) {
			return ModeContext.call(TradingMode.PAPER,
					() -> transactions.execute(status -> accounts.locked(userId).getCash()));
		}

		@Override
		public List<BrokerPosition> positions(long userId) {
			return List.of();
		}

		@Override
		public List<BrokerHolding> holdings(long userId) {
			return List.of();
		}

		@Override
		public Optional<BigDecimal> requiredMargin(long userId, MarginOrder order) {
			return margins.required(userId, order);
		}

		@Override
		public Optional<BasketMargin> basketMargin(long userId, List<MarginOrder> orders) {
			return margins.together(userId, orders);
		}
	}

	/** The trader's paper prices: the feed's live ones when it answers, else typed ones. */
	private record Prices(PaperPrices prices) implements BrokerPrices {

		@Override
		public Optional<Quote> quote(long userId, String instrument) {
			return prices.quote(userId, instrument);
		}

		@Override
		public Map<String, DayQuote> dayQuotes(long userId, Collection<String> instruments) {
			return read(userId, instruments).quotes();
		}

		@Override
		public Optional<SettlementPrice> settlementPrice(long userId, String spot, LocalDate day) {
			return prices.settlementPrice(userId, spot, day);
		}

		@Override
		public PriceRead read(long userId, Collection<String> instruments) {
			PaperPrices.Read read = prices.read(userId, instruments);
			Map<String, DayQuote> quotes = new LinkedHashMap<>();
			read.prices().forEach((name, p) -> quotes.put(name, dayQuote(name, p)));
			return new PriceRead(quotes, read.note(), read.loginNeeded());
		}

		private static DayQuote dayQuote(String name, PaperPrice p) {
			return new DayQuote(name, p.lastPrice(), p.previousClose(), p.at(), p.source());
		}
	}
}
