package com.algotrade.orderservice.broker;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import com.algotrade.orderservice.broker.port.BrokerAccount;
import com.algotrade.orderservice.broker.port.BrokerMarket;
import com.algotrade.orderservice.broker.port.BrokerOrders;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.broker.port.BrokerRules;
import com.algotrade.orderservice.broker.port.GttOrders;
import com.algotrade.orderservice.broker.port.PositionConversion;
import com.algotrade.security.brokersession.BrokerSessions;

/**
 * One broker as the rest of the service sees it: its profile and its ports. Every broker has
 * orders, rules, an account and prices; GTTs and position conversion only where the broker has
 * them, so shared code asks {@link #gtt()} instead of checking which broker it is.
 */
public final class Broker {

	private final BrokerProfile profile;
	private final BrokerOrders orders;
	private final BrokerRules rules;
	private final BrokerAccount account;
	private final BrokerPrices prices;
	private final GttOrders gtt;
	private final PositionConversion conversion;
	private final BrokerMarket market;
	private final BrokerSessions sessions;

	private Broker(Builder b) {
		this.profile = Objects.requireNonNull(b.profile, "profile");
		this.orders = Objects.requireNonNull(b.orders, "orders");
		this.rules = Objects.requireNonNull(b.rules, "rules");
		this.account = Objects.requireNonNull(b.account, "account");
		this.prices = Objects.requireNonNull(b.prices, "prices");
		this.gtt = b.gtt;
		this.conversion = b.conversion;
		this.market = b.market;
		this.sessions = b.sessions;
	}

	/** The same broker with some parts replaced, e.g. its orders behind a rate gate. */
	public Builder toBuilder() {
		return new Builder(profile).orders(orders).rules(rules).account(account).prices(prices).gtt(gtt)
				.conversion(conversion).market(market).sessions(sessions);
	}

	public static Builder builder(BrokerProfile profile) {
		return new Builder(profile);
	}

	public String code() {
		return profile.code();
	}

	public BrokerProfile profile() {
		return profile;
	}

	public BrokerOrders orders() {
		return orders;
	}

	public BrokerRules rules() {
		return rules;
	}

	public BrokerAccount account() {
		return account;
	}

	public BrokerPrices prices() {
		return prices;
	}

	/** GTT triggers kept at the broker; empty where the broker has none. */
	public Optional<GttOrders> gtt() {
		return Optional.ofNullable(gtt);
	}

	/** Re-booking a position in another product; empty where the broker cannot. */
	public Optional<PositionConversion> conversion() {
		return Optional.ofNullable(conversion);
	}

	/**
	 * Whose charges, contract sizes and margins apply to the trader's account here ({@link BrokerMarket#codes}): this
	 * broker's own, unless it says otherwise.
	 */
	public List<String> marketCodes(long userId) {
		if (market != null) {
			return market.codes(userId);
		}
		return profile.marketCode() == null ? List.of() : List.of(profile.marketCode());
	}

	/**
	 * Whether the trader is logged in to this broker today; never at one that has no logins (paper).
	 *
	 * @throws com.algotrade.security.brokersession.BrokerSessionException when that cannot be read
	 */
	public boolean loggedIn(long userId) {
		return sessions != null && sessions.find(userId).isPresent();
	}

	@Override
	public String toString() {
		return "Broker[" + profile.code() + "]";
	}

	public static final class Builder {

		private final BrokerProfile profile;
		private BrokerOrders orders;
		private BrokerRules rules;
		private BrokerAccount account;
		private BrokerPrices prices;
		private GttOrders gtt;
		private PositionConversion conversion;
		private BrokerMarket market;
		private BrokerSessions sessions;

		private Builder(BrokerProfile profile) {
			this.profile = profile;
		}

		public Builder orders(BrokerOrders orders) {
			this.orders = orders;
			return this;
		}

		public Builder rules(BrokerRules rules) {
			this.rules = rules;
			return this;
		}

		public Builder account(BrokerAccount account) {
			this.account = account;
			return this;
		}

		public Builder prices(BrokerPrices prices) {
			this.prices = prices;
			return this;
		}

		public Builder gtt(GttOrders gtt) {
			this.gtt = gtt;
			return this;
		}

		public Builder conversion(PositionConversion conversion) {
			this.conversion = conversion;
			return this;
		}

		/** Unset: the broker's own ({@link BrokerProfile#marketCode}). */
		public Builder market(BrokerMarket market) {
			this.market = market;
			return this;
		}

		public Builder sessions(BrokerSessions sessions) {
			this.sessions = sessions;
			return this;
		}

		public Broker build() {
			return new Broker(this);
		}
	}
}
