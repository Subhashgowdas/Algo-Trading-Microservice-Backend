package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.charges.MtfRates;
import com.algotrade.orderservice.charges.Segment;
import com.algotrade.orderservice.contracts.ContractSpecs;
import com.algotrade.orderservice.discipline.AccountState;
import com.algotrade.orderservice.discipline.Contract;
import com.algotrade.orderservice.discipline.Decision.Largest;
import com.algotrade.orderservice.discipline.DisciplineEngine;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Margin;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.discipline.TradingRules;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.paper.PaperAccounts;
import com.algotrade.orderservice.trading.MarginTable.ProductMargin;
import com.algotrade.orderservice.trading.PlanInputs.Live;

/**
 * The margin calculator: what an instrument needs in each product, how many the trader's money limits allow,
 * and what MTF costs a day. The same margins, limits and rates a plan is judged with, so the two agree.
 */
@Service
public class MarginCalculator {

	private final BrokerSides sides;
	private final PlanInputs inputs;
	private final PaperAccounts accounts;
	private final ContractSpecs contracts;
	private final MtfRates mtf;
	private final Clock clock;
	private final TransactionTemplate write;

	MarginCalculator(BrokerSides sides, PlanInputs inputs, PaperAccounts accounts, ContractSpecs contracts, MtfRates mtf,
			Clock clock, PlatformTransactionManager transactionManager) {
		this.sides = sides;
		this.inputs = inputs;
		this.accounts = accounts;
		this.contracts = contracts;
		this.mtf = mtf;
		this.clock = clock;
		this.write = new TransactionTemplate(transactionManager);
	}

	/**
	 * @param quantity null: one lot
	 * @param price    null: the last price
	 */
	public MarginTable table(long userId, Set<String> roles, String brokerCode, String instrument, Side side,
			Integer quantity, BigDecimal price) {
		String code = sides.brokerFor(brokerCode);
		Broker broker = sides.broker(code);
		PlanInstrument on = inputs.instrument(code, instrument, clock.instant());
		TradingRules rules = inputs.rules(userId, roles, code);
		Live data = inputs.live(userId, code, instrument);
		Quote quote = data == null ? inputs.paperQuote(userId, code, null, instrument) : data.quote();
		BigDecimal at = price != null ? price : quote == null ? null : quote.lastPrice();
		if (at == null || at.signum() <= 0) {
			throw new TradingException(TradingError.NO_PRICE, "No price for " + instrument + ": give one to calculate with.");
		}
		Contract contract = contracts.contract(userId, code, instrument).struckAt(on.strike());
		if (contract.problem() != null) {
			throw new TradingException(TradingError.NO_MULTIPLIER, contract.problem());
		}
		int lot = inputs.lot(instrument, data, broker);
		int count = quantity == null ? lot : quantity;
		if (count < 1) {
			throw new TradingException(TradingError.INVALID_REQUEST, "The quantity must be at least 1.");
		}
		AccountState state = write.execute(tx -> inputs.state(userId,
				data == null ? accounts.locked(userId).getCash() : data.funds(), code, rules, on));
		BigDecimal value = money(at.multiply(BigDecimal.valueOf(count)).multiply(contract.units()));
		List<ProductMargin> products = offered(broker, instrument, side).stream().map(product -> {
			Margin margin = inputs.margin(userId, new PlanRequest(code, instrument, side, EntryType.LIMIT, at, null, null,
					count, new EntryChoices(product, Variety.REGULAR, Validity.DAY, null, null)), data, quote);
			Largest largest = DisciplineEngine.affordable(rules, state, instrument, side, at, lot, contract, margin);
			return row(userId, code, instrument, product, count, value, margin, largest);
		}).toList();
		return new MarginTable(code, instrument, side, count, lot, contract.units(), at, value,
				DisciplineEngine.status(rules, state, clock.instant()).availableMargin(), products);
	}

	private ProductMargin row(long userId, String brokerCode, String instrument, Product product, int quantity, BigDecimal value,
			Margin margin, Largest largest) {
		if (!margin.known()) {
			return new ProductMargin(product, null, null, 0, null, null, null, margin.note());
		}
		BigDecimal needed = margin.perUnit() == null ? value : money(margin.perUnit().multiply(BigDecimal.valueOf(quantity)));
		BigDecimal leverage = needed.signum() == 0 ? null : value.divide(needed, 2, RoundingMode.HALF_UP);
		BigDecimal borrowed = product == Product.MTF ? value.subtract(needed).max(BigDecimal.ZERO) : null;
		BigDecimal interest = borrowed == null ? null
				: mtf.interest(sides.ratesBroker(brokerCode, userId), Segment.exchangeOf(instrument), borrowed, clock.instant())
						.map(MtfRates.Cost::total).orElse(null);
		return new ProductMargin(product, needed, leverage, largest.quantity(), largest.limit(), borrowed, interest,
				margin.note());
	}

	/** The products the broker takes for the instrument; shares are sold short intraday only. */
	private static List<Product> offered(Broker broker, String instrument, Side side) {
		boolean shares = Exchange.ofInstrument(instrument).map(Exchange::isEquity).orElse(false);
		return Arrays.stream(Product.values())
				.filter(p -> side == Side.LONG || !shares || p == Product.MIS)
				.filter(p -> broker.profile().refusal(OrderType.LIMIT, OrderOptions.regular(p))
						.or(() -> broker.rules().refusal(instrument, OrderType.LIMIT, OrderOptions.regular(p))).isEmpty())
				.toList();
	}

	private static BigDecimal money(BigDecimal value) {
		return value.setScale(2, RoundingMode.HALF_UP);
	}
}
