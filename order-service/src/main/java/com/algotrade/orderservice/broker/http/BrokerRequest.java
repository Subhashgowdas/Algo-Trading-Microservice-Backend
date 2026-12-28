package com.algotrade.orderservice.broker.http;

import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.util.MultiValueMap;
import tools.jackson.databind.json.JsonMapper;

/**
 * One call as the broker documents it: the method, the path (with its query) and what it carries.
 *
 * @param type the body's type, null without a body
 * @param body a form, or JSON as text (written here, so its length is sent with it)
 */
public record BrokerRequest(HttpMethod method, String path, MediaType type, Object body) {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	public static BrokerRequest get(String path) {
		return new BrokerRequest(HttpMethod.GET, path, null, null);
	}

	public static BrokerRequest delete(String path) {
		return new BrokerRequest(HttpMethod.DELETE, path, null, null);
	}

	public static BrokerRequest form(HttpMethod method, String path, MultiValueMap<String, String> form) {
		return new BrokerRequest(method, path, MediaType.APPLICATION_FORM_URLENCODED, form);
	}

	public static BrokerRequest json(HttpMethod method, String path, Object body) {
		return new BrokerRequest(method, path, MediaType.APPLICATION_JSON, JSON.writeValueAsString(body));
	}
}
