package com.algotrade.marketdata.kite;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.algotrade.marketdata.port.TickerChannel;
import com.algotrade.marketdata.port.TickerProtocol;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.security.brokersession.BrokerSession;

/**
 * Kite's ticker (kite.trade/docs/connect/v3/websocket): the login is in the address, subscriptions are JSON and
 * prices are binary ({@link TickParser}). Kite beats every second, so silence means the connection is gone. Text
 * messages are errors and notices; order updates come too and are ignored (order-service has its own socket).
 */
public class KiteTicker implements TickerProtocol {

	/** Instruments per subscribe message. */
	private static final int CHUNK = 200;

	private final URI url;
	private final int capacity;
	private final Duration silentFor;
	private final JsonMapper json = JsonMapper.builder().build();

	/** @param capacity Kite takes at most 3000 instruments on one socket */
	public KiteTicker(URI url, int capacity, Duration silentFor) {
		this.url = url;
		this.capacity = capacity;
		this.silentFor = silentFor;
	}

	@Override
	public TickerChannel open(BrokerSession session) {
		return new Channel(address(session));
	}

	private URI address(BrokerSession session) {
		String query = "api_key=" + URLEncoder.encode(session.apiKey(), StandardCharsets.UTF_8) + "&access_token="
				+ URLEncoder.encode(session.accessToken(), StandardCharsets.UTF_8);
		return URI.create(url + (url.toString().contains("?") ? "&" : "?") + query);
	}

	private final class Channel implements TickerChannel {

		private final URI uri;

		Channel(URI uri) {
			this.uri = uri;
		}

		@Override
		public URI uri() {
			return uri;
		}

		@Override
		public int capacity() {
			return capacity;
		}

		@Override
		public Duration silentFor() {
			return silentFor;
		}

		@Override
		public List<Frame> change(Map<Long, Mode> before, Map<Long, Mode> after) {
			List<Frame> frames = new ArrayList<>();
			each(before.keySet().stream().filter(t -> !after.containsKey(t)).toList(),
					chunk -> "{\"a\":\"unsubscribe\",\"v\":" + chunk + "}", frames);
			each(after.keySet().stream().filter(t -> !before.containsKey(t)).toList(),
					chunk -> "{\"a\":\"subscribe\",\"v\":" + chunk + "}", frames);
			Map<Mode, List<Long>> modes = new EnumMap<>(Mode.class);
			after.forEach((token, mode) -> {
				if (before.get(token) != mode) {
					modes.computeIfAbsent(mode, m -> new ArrayList<>()).add(token);
				}
			});
			modes.forEach((mode, tokens) -> each(tokens,
					chunk -> "{\"a\":\"mode\",\"v\":[\"" + mode.wire() + "\"," + chunk + "]}", frames));
			return frames;
		}

		private static void each(List<Long> tokens, java.util.function.Function<List<Long>, String> message, List<Frame> frames) {
			for (int i = 0; i < tokens.size(); i += CHUNK) {
				frames.add(new Frame.Text(message.apply(tokens.subList(i, Math.min(tokens.size(), i + CHUNK)))));
			}
		}

		@Override
		public Message read(ByteBuffer binary, Instant receivedAt) {
			return Message.ticks(TickParser.parse(binary, receivedAt));
		}

		@Override
		public Message read(String text) {
			JsonNode root;
			try {
				root = json.readTree(text);
			} catch (JacksonException e) {
				return Message.NOTHING;
			}
			String type = KiteHttp.text(root.path("type"));
			return "error".equals(type) || "message".equals(type) ? Message.notice(KiteHttp.text(root.path("data")))
					: Message.NOTHING;
		}
	}
}
