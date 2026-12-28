package com.algotrade.orderservice.broker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.PriceRead;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.trading.OrderType;

/**
 * What every broker promises the rest of the service, whatever is behind it. A broker's own test
 * extends this and gives its {@link Broker} (live ones against a simulated API).
 */
public abstract class BrokerContract {

	protected static final long USER = 7;
	static final String EQUITY = "NSE:INFY";
	static final String FUTURE = "NFO:NIFTY26DECFUT";

	/** The broker under test, ready to be asked. */
	protected abstract Broker broker();

	@Test
	void itsProfileIsComplete() {
		BrokerProfile profile = broker().profile();

		assertThat(profile.orderTypes()).contains(OrderType.MARKET, OrderType.LIMIT);
		assertThat(profile.varieties()).contains(Variety.REGULAR);
		assertThat(profile.validities()).contains(Validity.DAY);
		assertThat(profile.products()).isNotEmpty();
		assertThat(profile.maxModifications()).isPositive();
		assertThat(profile.ordersPerSecond()).isPositive();
		assertThat(profile.freezeHandling()).isNotNull();
		assertThat(profile.name()).isNotBlank();
		if (profile.simulated()) {
			assertThat(profile.pricedAs()).as("a simulated broker is priced as a live one, or by typed prices")
					.isNotEqualTo(profile.code());
		} else {
			assertThat(profile.marketCode()).isEqualTo(profile.code());
		}
	}

	@Test
	void anIntradayProductHasItsSquareOffTimes() {
		BrokerProfile profile = broker().profile();
		Map<String, LocalTime> squareOff = profile.squareOff();

		assertThat(squareOff.keySet()).allSatisfy(exchange -> assertThat(Exchange.find(exchange)).isPresent());
		if (profile.products().contains(Product.MIS) && !profile.simulated()) {
			assertThat(squareOff).containsKeys(Exchange.NSE.name(), Exchange.NFO.name());
		}
	}

	@Test
	void theDefaultProductIsOneItTakes() {
		Broker broker = broker();

		for (String instrument : List.of(EQUITY, FUTURE)) {
			assertThat(broker.profile().products()).contains(broker.rules().defaultProduct(instrument));
		}
	}

	@Test
	void aPlainLimitOrderIsAllowed() {
		Broker broker = broker();
		OrderOptions plain = OrderOptions.regular(broker.rules().defaultProduct(EQUITY));

		assertThat(broker.profile().refusal(OrderType.LIMIT, plain)).isEmpty();
		assertThat(broker.rules().refusal(EQUITY, OrderType.LIMIT, plain)).isEmpty();
	}

	@Test
	void whatItsProfileDoesNotOfferIsRefusedBeforeItIsAsked() {
		Broker broker = broker();
		Product product = broker.rules().defaultProduct(EQUITY);

		for (OrderType type : OrderType.values()) {
			if (!broker.profile().orderTypes().contains(type)) {
				assertThat(broker.profile().refusal(type, OrderOptions.regular(product))).as(type.name()).isPresent();
			}
		}
		for (Variety variety : Variety.values()) {
			if (variety != Variety.GTT && !broker.profile().varieties().contains(variety)) {
				assertThat(broker.profile().refusal(OrderType.LIMIT,
						new OrderOptions(variety, product, Validity.DAY, null, null, null))).as(variety.name()).isPresent();
			}
		}
	}

	@Test
	void aBrokerOffersGttExactlyWhenItCanPlaceThem() {
		Broker broker = broker();

		assertThat(broker.gtt().isPresent()).isEqualTo(broker.profile().varieties().contains(Variety.GTT));
	}

	@Test
	void readingPricesForAScreenNeverThrows() {
		PriceRead read = broker().prices().read(USER, List.of(EQUITY));

		assertThat(read).isNotNull();
		assertThat(read.quotes()).isNotNull();
		if (read.quotes().isEmpty()) {
			assertThat(read.note()).as("no price is always said why").isNotBlank();
		}
	}

	@Test
	void anOrderItNeverTookIsNotFound() {
		assertThat(broker().orders().findByTag(USER, "ATNEVERSENT001")).isEmpty();
	}
}
