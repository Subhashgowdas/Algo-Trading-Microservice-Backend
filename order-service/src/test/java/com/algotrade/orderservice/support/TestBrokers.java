package com.algotrade.orderservice.support;

import static org.mockito.Mockito.mock;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.FreezeHandling;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.broker.port.BrokerAccount;
import com.algotrade.orderservice.broker.port.BrokerMarket;
import com.algotrade.orderservice.broker.port.BrokerOrders;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.broker.port.BrokerRules;
import com.algotrade.orderservice.marketdata.MarketDataPrices;
import com.algotrade.orderservice.paper.PaperAccounts;
import com.algotrade.orderservice.paper.PaperBroker;
import com.algotrade.orderservice.paper.PaperExchange;
import com.algotrade.orderservice.paper.PaperMargins;
import com.algotrade.orderservice.paper.PaperPrices;
import com.algotrade.orderservice.paper.PaperProperties;
import com.algotrade.orderservice.trading.OrderType;

/** Brokers for tests that need a registry but not a real broker's orders. */
public final class TestBrokers {

	/** Allows every order; a plan naming no product is CNC. */
	public static final BrokerRules ALLOW_ALL = new BrokerRules() {
		@Override
		public Optional<String> refusal(String instrument, OrderType type, OrderOptions options) {
			return Optional.empty();
		}

		@Override
		public Product defaultProduct(String instrument) {
			return Product.CNC;
		}
	};

	/** The exchanges' intraday square-off times, as the Indian brokers use them. */
	public static final Map<String, LocalTime> SQUARE_OFF = Map.of("NSE", LocalTime.of(15, 25), "BSE",
			LocalTime.of(15, 25), "NFO", LocalTime.of(15, 26), "BFO", LocalTime.of(15, 26), "CDS", LocalTime.of(16, 45),
			"BCD", LocalTime.of(16, 45), "MCX", LocalTime.of(23, 30));

	/** For brokers whose prices a test never reads. */
	public static final BrokerPrices NO_PRICES = MarketDataPrices.off("Prices are not read in this test.");

	private TestBrokers() {}

	/** A live broker offering everything, as a broker with no limits of its own would. */
	public static BrokerProfile profile(String code) {
		return new BrokerProfile(code, false, code, EnumSet.allOf(OrderType.class), EnumSet.allOf(Variety.class),
				EnumSet.allOf(Product.class), EnumSet.allOf(Validity.class), 25, 10, FreezeHandling.REFUSE, SQUARE_OFF);
	}

	/** A live broker with these prices; its orders and account are mocks. */
	public static Broker live(String code, BrokerPrices prices) {
		return live(code, prices, mock(BrokerAccount.class));
	}

	public static Broker live(String code, BrokerPrices prices, BrokerAccount account) {
		return Broker.builder(profile(code)).orders(mock(BrokerOrders.class)).rules(ALLOW_ALL).account(account)
				.prices(prices).build();
	}

	/** Paper priced as {@code feed} (null: no feed), for tests that only need its profile. */
	public static Broker paper(String feed) {
		return paper(new PaperProperties(BigDecimal.ONE, feed, null), mock(PaperPrices.class));
	}

	/** Paper priced by these paper prices; it takes no orders and holds no cash here. */
	public static Broker paper(PaperProperties properties, PaperPrices prices) {
		return PaperBroker.create(properties, mock(PaperExchange.class), prices, mock(PaperMargins.class), mock(PaperAccounts.class),
				mock(TransactionTemplate.class));
	}

	/** Paper that goes by {@code market}, the brokers its traders are logged in to. */
	public static Broker paper(String feed, BrokerMarket market) {
		return paper(feed).toBuilder().market(market).build();
	}

	public static BrokerRegistry registry(Broker... brokers) {
		return new BrokerRegistry(List.of(brokers));
	}
}
