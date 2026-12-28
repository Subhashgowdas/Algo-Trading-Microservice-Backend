package com.algotrade.orderservice.watchlist;

import java.util.List;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import com.algotrade.orderservice.watchlist.WatchlistDtos.Group;

/** A watchlist's groups, stored as JSON. */
@Converter
class GroupsJson implements AttributeConverter<List<Group>, String> {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final TypeReference<List<Group>> GROUPS = new TypeReference<>() {};

	@Override
	public String convertToDatabaseColumn(List<Group> groups) {
		return groups == null ? null : JSON.writeValueAsString(groups);
	}

	@Override
	public List<Group> convertToEntityAttribute(String json) {
		return json == null ? null : JSON.readValue(json, GROUPS);
	}
}
