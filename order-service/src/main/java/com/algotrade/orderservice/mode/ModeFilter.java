package com.algotrade.orderservice.mode;

import java.io.IOException;
import java.util.Locale;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.transaction.TransactionException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

import com.algotrade.security.AuthenticatedUser;
import com.algotrade.security.CurrentUser;
import com.algotrade.security.web.ProblemDetails;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * Puts each trading request on one side, after Spring Security has said who the user is:
 * <ul>
 *   <li>{@code /api/paper/**}: always PAPER.</li>
 *   <li>{@code /api/trading/**}, {@code /api/settings/**} (paper rules and live rules are apart),
 *       {@code /api/market/**} and {@code /api/instruments/**} (each account sees its own broker's
 *       prices and list only): the side the user's switch is on ({@link TraderModeService}). The
 *       client says which side it is showing in {@value #HEADER}; when that is not the switch (the
 *       user switched in another tab), nothing runs: 409 MODE_CHANGED, and the screen reloads.
 *       Without the header the switch decides, unless {@code app.trading.mode.header-required}.</li>
 *   <li>{@code /api/trading/mode} (the switch itself) and {@code /api/trading/kill-switch} (which
 *       works across both sides) run on neither.</li>
 * </ul>
 * Everything else (admin settings, watchlists) runs on neither side: it can reach only the shared
 * tables.
 * <p>
 * Registered by {@link ModeConfig} to run after Spring Security's filters.
 */
public class ModeFilter extends OncePerRequestFilter {

	public static final String HEADER = "X-Trading-Mode";

	private final TraderModeService modes;
	private final JsonMapper json;
	private final boolean headerRequired;
	private final HandlerExceptionResolver failures;

	/** @param failures answers a failed read of the switch as a controller's failure is answered (503 in an outage) */
	public ModeFilter(TraderModeService modes, JsonMapper json, boolean headerRequired,
			HandlerExceptionResolver failures) {
		this.modes = modes;
		this.json = json;
		this.headerRequired = headerRequired;
		this.failures = failures;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String path = request.getRequestURI().substring(request.getContextPath().length());
		String header = request.getHeader(HEADER);
		TradingMode asked;
		try {
			asked = header == null || header.isBlank() ? null : TradingMode.valueOf(header.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException e) {
			refuse(request, response, HttpStatus.BAD_REQUEST, "INVALID_MODE", HEADER + " is PAPER or LIVE.");
			return;
		}
		TradingMode mode;
		if (under(path, "/api/paper")) {
			if (asked == TradingMode.LIVE) {
				refuse(request, response, HttpStatus.CONFLICT, "MODE_MISMATCH", "Paper controls work on paper only.");
				return;
			}
			mode = TradingMode.PAPER;
		} else if (under(path, "/api/settings") || under(path, "/api/market") || under(path, "/api/instruments")
				|| (under(path, "/api/trading") && !under(path, "/api/trading/mode")
						&& !under(path, "/api/trading/kill-switch"))) {
			AuthenticatedUser user = CurrentUser.find().orElse(null);
			if (user == null) {
				chain.doFilter(request, response); // refused by security on its own
				return;
			}
			TradingMode switched;
			try {
				switched = modes.current(user.userId());
			} catch (DataAccessException | TransactionException e) {
				failures.resolveException(request, response, null, e);
				return;
			}
			if (asked == null && headerRequired) {
				refuse(request, response, HttpStatus.BAD_REQUEST, "MODE_REQUIRED",
						"Say which side this screen is on: " + HEADER + ": PAPER or LIVE.");
				return;
			}
			if (asked != null && asked != switched) {
				refuse(request, response, HttpStatus.CONFLICT, "MODE_CHANGED", "You are working on " + switched
						+ " now (switched elsewhere), but this screen is on " + asked + ". Reload it; nothing was done.");
				return;
			}
			mode = switched;
		} else {
			chain.doFilter(request, response);
			return;
		}
		response.setHeader(HEADER, mode.name());
		run(mode, request, response, chain);
	}

	private static void run(TradingMode mode, HttpServletRequest request, HttpServletResponse response,
			FilterChain chain) throws ServletException, IOException {
		final class Thrown extends RuntimeException {
			private static final long serialVersionUID = 1L;

			Thrown(Exception cause) {
				super(cause);
			}
		}
		try {
			ModeContext.run(mode, () -> {
				try {
					chain.doFilter(request, response);
				} catch (IOException | ServletException e) {
					throw new Thrown(e);
				}
			});
		} catch (Thrown t) {
			if (t.getCause() instanceof IOException io) {
				throw io;
			}
			throw (ServletException) t.getCause();
		}
	}

	private static boolean under(String path, String prefix) {
		return path.equals(prefix) || path.startsWith(prefix + "/");
	}

	private void refuse(HttpServletRequest request, HttpServletResponse response, HttpStatus status, String code,
			String detail) throws IOException {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
		ProblemDetails.decorate(problem, code, request);
		response.setStatus(status.value());
		response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		response.setCharacterEncoding("UTF-8");
		json.writeValue(response.getOutputStream(), ProblemDetails.toMap(problem));
	}
}
