package com.algotrade.notification.reports;

import java.time.LocalDate;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import com.algotrade.notification.clients.TradingMode;
import com.algotrade.notification.reports.ReportRuns.Run;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** For admins: the reports done, and sending one now. */
@RestController
@RequestMapping("/api/admin/reports")
public class ReportAdminController {

	/** @param to the last day (null: today so far); @param userId only this trader (null: everyone who traded) */
	public record ReportRequest(@NotNull Period period, @NotNull TradingMode mode, LocalDate to, Long userId) {}

	public record ReportQueued(int emails) {}

	private final AuditReports reports;
	private final ReportRuns runs;

	ReportAdminController(AuditReports reports, ReportRuns runs) {
		this.reports = reports;
		this.runs = runs;
	}

	@GetMapping("/runs")
	public List<Run> runs(@RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
		return runs.latest(limit);
	}

	@PostMapping("/send")
	@ResponseStatus(HttpStatus.ACCEPTED)
	public ReportQueued send(@Valid @RequestBody ReportRequest body) {
		try {
			return new ReportQueued(reports.sendNow(body.period(), body.mode(), body.to(), body.userId()));
		} catch (RestClientException e) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "order-service did not give the audits. Try again later.", e);
		}
	}
}
