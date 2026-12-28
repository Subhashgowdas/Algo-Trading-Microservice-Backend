package com.algotrade.orderservice.trading;

import static com.algotrade.orderservice.trading.ScriptedBroker.Next.REJECT;
import static com.algotrade.orderservice.trading.ScriptedBroker.Next.TIMEOUT_LOST;
import static com.algotrade.orderservice.trading.ScriptedBroker.Next.TIMEOUT_PLACED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Side;

/**
 * Converting an open position's product: its stop and target come off first (so none is left in the
 * old product), the conversion goes once, and they go back in the new product, or in the old one if
 * the broker refuses. An unanswered conversion is never re-sent; the broker's positions settle it.
 */
class ConvertFlowTest {

	private static final EntryChoices MIS = new EntryChoices(Product.MIS, Variety.REGULAR, Validity.DAY, null, null);
	private static final EntryChoices CNC = new EntryChoices(Product.CNC, Variety.REGULAR, Validity.DAY, null, null);

	private final ScriptedGttBroker broker = new ScriptedGttBroker();
	private final TradingHarness h = new TradingHarness(broker);

	{
		broker.listener = h.manager;
	}

	@AfterEach
	void journalRebuildsTheTables() {
		for (TradePlan plan : h.plans) {
			assertThat(h.journalDifferences(plan.getId())).as("journal replay of plan " + plan.getId()).isEmpty();
		}
	}

	/** A long of 10 open at 100 (stop 98, target 104), in {@code choices}' product, as the broker holds it. */
	private long open(EntryChoices choices) {
		long id = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.MARKET, "100", "98", "104", 10, null, choices);
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");
		broker.positions.put("NSE:INFY|" + choices.product(), 10);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		return id;
	}

	private void verify(long id) {
		h.manager.verifyConvert(id, false);
	}

	private List<BrokerOrder> live(long id, OrderRole role) {
		return h.ordersOf(id).stream().filter(o -> o.getRole() == role && o.getStatus() == OrderStatus.OPEN).toList();
	}

	@Test
	void anIntradayPositionBecomesCncAndIsProtectedByAGtt() {
		long id = open(MIS);

		h.convert(id, Product.CNC);

		assertThat(h.ordersOf(id).stream().filter(o -> o.getRole() != OrderRole.ENTRY))
				.allSatisfy(o -> assertThat(o.getStatus()).isEqualTo(OrderStatus.CANCELLED));
		assertThat(broker.converts).singleElement().satisfies(c -> {
			assertThat(c.from()).isEqualTo(Product.MIS);
			assertThat(c.to()).isEqualTo(Product.CNC);
			assertThat(c.side()).isEqualTo(OrderSide.BUY);
			assertThat(c.quantity()).isEqualTo(10);
			assertThat(c.overnight()).isFalse(); // opened today
		});
		TradePlan plan = h.plan(id);
		assertThat(plan.getProduct()).isEqualTo(Product.CNC);
		assertThat(plan.isConvertRequested()).isFalse();
		// Held overnight now: one two-leg GTT in CNC.
		GttTrigger protect = h.gtt(id, GttTrigger.Role.PROTECT);
		assertThat(protect.getState()).isEqualTo(GttTrigger.State.ACTIVE);
		assertThat(broker.gttPlaced.getLast().legs()).allSatisfy(leg -> assertThat(leg.product()).isEqualTo(Product.CNC));
		assertThat(h.eventTypes(id)).contains("CONVERT_REQUESTED", "CONVERT_SENT", "CONVERTED");
	}

	@Test
	void theConvertedPositionSetsAsideItsNewProductsMargin() {
		long id = open(MIS);

		h.convert(id, Product.CNC, new BigDecimal("1000"));
		assertThat(h.plan(id).getBlockedAmount()).isEqualByComparingTo("1000");

		h.convert(id, Product.MIS, new BigDecimal("200"));
		assertThat(h.plan(id).getBlockedAmount()).isEqualByComparingTo("200");
	}

	@Test
	void aRefusedConversionKeepsTheOldMargin() {
		long id = open(MIS);
		BigDecimal before = h.plan(id).getBlockedAmount();
		broker.thenConvert(REJECT);

		h.convert(id, Product.CNC, before.add(new BigDecimal("5000")));

		assertThat(h.plan(id).getBlockedAmount()).isEqualByComparingTo(before);
	}

	@Test
	void aCncPositionBecomesIntradayAfterItsGttIsDeleted() {
		long id = open(CNC);
		GttTrigger gtt = h.gtt(id, GttTrigger.Role.PROTECT);

		h.convert(id, Product.MIS);

		assertThat(broker.gttDeletes).containsExactly(gtt.getBrokerGttId());
		assertThat(gtt.getState()).isEqualTo(GttTrigger.State.DELETED);
		assertThat(broker.converts).singleElement().satisfies(c -> assertThat(c.to()).isEqualTo(Product.MIS));
		assertThat(h.plan(id).getProduct()).isEqualTo(Product.MIS);
		assertThat(live(id, OrderRole.STOP)).singleElement()
				.satisfies(o -> assertThat(o.options().product()).isEqualTo(Product.MIS));
		assertThat(live(id, OrderRole.TARGET)).hasSize(1);
	}

	@Test
	void aPositionFromAnEarlierDayIsConvertedAsOvernight() {
		long id = open(CNC);
		h.clock.advance(Duration.ofDays(1));

		h.convert(id, Product.MIS);

		assertThat(broker.converts.getFirst().overnight()).isTrue();
	}

	@Test
	void aRefusedConversionPutsTheStopAndTargetBackInTheOldProduct() {
		long id = open(MIS);
		broker.thenConvert(REJECT);

		h.convert(id, Product.CNC);

		assertThat(h.plan(id).getProduct()).isEqualTo(Product.MIS);
		assertThat(h.plan(id).isConvertRequested()).isFalse();
		assertThat(live(id, OrderRole.STOP)).singleElement()
				.satisfies(o -> assertThat(o.options().product()).isEqualTo(Product.MIS));
		assertThat(h.gttsOf(id)).isEmpty();
		assertThat(h.eventTypes(id)).contains("CONVERT_FAILED");
	}

	@Test
	void anUnansweredConversionIsNeverResentAndTheBrokersPositionsSettleIt() {
		long id = open(MIS);
		broker.thenConvert(TIMEOUT_PLACED);

		h.convert(id, Product.CNC);

		TradePlan plan = h.plan(id);
		assertThat(plan.isConvertSent()).isTrue();
		assertThat(plan.getProduct()).isEqualTo(Product.MIS);
		assertThat(h.gttsOf(id)).isEmpty(); // unprotected until it settles: nothing placed in a product we do not know
		assertThat(live(id, OrderRole.STOP)).isEmpty();

		h.clock.advance(Duration.ofSeconds(2));
		verify(id);

		assertThat(broker.converts).hasSize(1);
		assertThat(plan.getProduct()).isEqualTo(Product.CNC);
		assertThat(h.gtt(id, GttTrigger.Role.PROTECT).getState()).isEqualTo(GttTrigger.State.ACTIVE);
	}

	@Test
	void aConversionThatNeverArrivedIsGivenUpAfterTheLastLookup() {
		long id = open(MIS);
		broker.thenConvert(TIMEOUT_LOST);

		h.convert(id, Product.CNC);
		TradePlan plan = h.plan(id);
		for (int i = 0; i < OrderManager.LOOKUPS.size() - 1; i++) {
			verify(id);
			assertThat(plan.isConvertSent()).as("lookup " + (i + 1)).isTrue();
		}
		verify(id);

		assertThat(broker.converts).hasSize(1);
		assertThat(plan.isConvertRequested()).isFalse();
		assertThat(plan.getProduct()).isEqualTo(Product.MIS);
		assertThat(live(id, OrderRole.STOP)).hasSize(1);
		assertThat(h.eventTypes(id)).contains("CONVERT_FAILED");
	}

	@Test
	void onStartUpAConversionNotInThePositionsIsGivenUpAtOnce() {
		long id = open(MIS);
		broker.thenConvert(TIMEOUT_LOST);
		h.convert(id, Product.CNC);

		h.manager.verifyConvert(id, true);

		assertThat(h.plan(id).isConvertRequested()).isFalse();
		assertThat(live(id, OrderRole.STOP)).hasSize(1);
	}

	@Test
	void unreadablePositionsAreAskedAgainLater() {
		long id = open(MIS);
		broker.thenConvert(TIMEOUT_LOST);
		h.convert(id, Product.CNC);
		broker.positionsFail = true;

		verify(id);

		TradePlan plan = h.plan(id);
		assertThat(plan.isConvertSent()).isTrue();
		assertThat(plan.getConvertNextCheckAt()).isEqualTo(h.clock.instant().plus(OrderManager.LOOKUP_RETRY));
	}

	@Test
	void anExitAskedForWhileTheConversionIsUnsettledWaitsForIt() {
		long id = open(MIS);
		broker.thenConvert(TIMEOUT_PLACED);
		h.convert(id, Product.CNC);

		h.manager.exit(TradingHarness.USER, id);

		assertThat(h.ordersOf(id).stream().filter(o -> o.getRole() == OrderRole.EXIT)).isEmpty();
		verify(id);
		BrokerOrder exit = h.order(id, OrderRole.EXIT);
		assertThat(exit.options().product()).isEqualTo(Product.CNC); // in the product the broker settled on
		assertThat(h.gttsOf(id)).isEmpty();
	}

	@Test
	void anExitBeforeTheConversionIsSentDropsIt() {
		long id = open(MIS);
		broker.cancelsTimeOut = true; // the stop and target are still coming off

		h.convert(id, Product.CNC);
		h.manager.exit(TradingHarness.USER, id);

		TradePlan plan = h.plan(id);
		assertThat(plan.isConvertRequested()).isFalse();
		assertThat(plan.isExitRequested()).isTrue();
		assertThat(broker.converts).isEmpty();
		assertThat(h.eventTypes(id)).contains("CONVERT_DROPPED");
	}

	@Test
	void aStopThatFillsAsItComesOffClosesThePositionAndDropsTheConversion() {
		long id = open(MIS);
		broker.cancelsTimeOut = true;
		h.convert(id, Product.CNC);

		broker.fill(h.order(id, OrderRole.STOP).getTag(), "98");

		TradePlan plan = h.plan(id);
		assertThat(plan.getStatus()).isEqualTo(PlanStatus.CLOSED);
		assertThat(plan.isConvertRequested()).isFalse();
		assertThat(broker.converts).isEmpty();
	}

	@Test
	void aPositionCannotChangeOrConvertAgainWhileConverting() {
		long id = open(MIS);
		broker.thenConvert(TIMEOUT_PLACED);
		h.convert(id, Product.CNC);

		assertThatThrownBy(() -> h.change(id, null, "99", null, "k1"))
				.hasFieldOrPropertyWithValue("code", "CONVERT_IN_PROGRESS");
		assertThatThrownBy(() -> h.convert(id, Product.CNC))
				.hasFieldOrPropertyWithValue("code", "CONVERT_IN_PROGRESS");
	}

	@Test
	void aConversionAskedForAgainOnStartUpGoesOn() {
		long id = open(MIS);
		broker.cancelsTimeOut = true;
		h.convert(id, Product.CNC);
		broker.cancelsTimeOut = false;
		// the cancels were lost; on start-up they are asked again and the conversion goes once they are done
		for (BrokerOrder o : h.ordersOf(id)) {
			if (o.getRole() != OrderRole.ENTRY) {
				h.manager.lookup(o.getId(), false);
			}
		}

		h.manager.resumeConvert(id);

		assertThat(broker.converts).hasSize(1);
		assertThat(h.plan(id).getProduct()).isEqualTo(Product.CNC);
	}
}
