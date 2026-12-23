package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.util.List;

/**
 * A plan's charges: each fill as recorded, then the corrections of its fills; {@code total} is the
 * plan's charges (null: some part was not recorded).
 */
public record PlanChargesView(List<FillChargeView> fills, List<ChargeAdjustmentView> adjustments, BigDecimal total) {}
