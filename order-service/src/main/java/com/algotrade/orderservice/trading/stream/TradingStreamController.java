package com.algotrade.orderservice.trading.stream;

import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.security.AuthenticatedUser;

/** Live order updates for the trader's open screens, on the side they are working on ({@link TradingStream}). */
@RestController
public class TradingStreamController {

	private final TradingStream stream;

	public TradingStreamController(TradingStream stream) {
		this.stream = stream;
	}

	@GetMapping(path = "/api/trading/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	public SseEmitter open(@AuthenticationPrincipal AuthenticatedUser user) {
		return stream.open(user.userId(), ModeContext.require());
	}
}
