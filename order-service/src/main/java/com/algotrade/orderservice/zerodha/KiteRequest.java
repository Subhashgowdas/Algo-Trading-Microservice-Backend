package com.algotrade.orderservice.zerodha;

import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.util.MultiValueMap;

import tools.jackson.databind.json.JsonMapper;

/**
 * One call as Kite documents it: the method, the path (with its query) and what it carries.
 *
 * @param type the body's type, null without a body
 * @param body a form, or JSON as text
 */
record KiteRequest(HttpMethod method, String path, MediaType type, Object body) {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	static KiteRequest get(String path) {
		return new KiteRequest(HttpMethod.GET, path, null, null);
	}

	static KiteRequest delete(String path) {
		return new KiteRequest(HttpMethod.DELETE, path, null, null);
	}

	static KiteRequest post(String path, MultiValueMap<String, String> form) {
		return new KiteRequest(HttpMethod.POST, path, MediaType.APPLICATION_FORM_URLENCODED, form);
	}

	static KiteRequest put(String path, MultiValueMap<String, String> form) {
		return new KiteRequest(HttpMethod.PUT, path, MediaType.APPLICATION_FORM_URLENCODED, form);
	}

	/** A POST with a JSON body (Kite's margin calculator takes one), written here so its length is sent with it. */
	static KiteRequest postJson(String path, Object body) {
		return new KiteRequest(HttpMethod.POST, path, MediaType.APPLICATION_JSON, JSON.writeValueAsString(body));
	}
}
