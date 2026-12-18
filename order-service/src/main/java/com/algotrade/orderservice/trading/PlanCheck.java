package com.algotrade.orderservice.trading;

import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.Layer;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** One check of the decision, as stored with its plan. */
@Embeddable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PlanCheck {

	@Column(nullable = false, length = 40)
	private String code;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 15)
	private Layer layer;

	@Column(nullable = false)
	private boolean passed;

	@Column(nullable = false, length = 300)
	private String message;

	static PlanCheck of(Check check) {
		PlanCheck stored = new PlanCheck();
		stored.code = check.code();
		stored.layer = check.layer();
		stored.passed = check.passed();
		stored.message = check.message().length() > 300 ? check.message().substring(0, 300) : check.message();
		return stored;
	}

	public Check toCheck() {
		return new Check(code, layer, passed, message);
	}
}
