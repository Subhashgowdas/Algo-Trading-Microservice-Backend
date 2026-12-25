package com.algotrade.orderservice.basket;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import tools.jackson.databind.json.JsonMapper;

/** A basket item's ticket, stored as JSON. */
@Converter
class ItemJson implements AttributeConverter<BasketDtos.ItemBody, String> {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Override
	public String convertToDatabaseColumn(BasketDtos.ItemBody item) {
		return item == null ? null : JSON.writeValueAsString(item);
	}

	@Override
	public BasketDtos.ItemBody convertToEntityAttribute(String json) {
		return json == null ? null : JSON.readValue(json, BasketDtos.ItemBody.class);
	}
}
