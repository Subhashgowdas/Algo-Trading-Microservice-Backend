package com.algotrade.orderservice.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;
import com.algotrade.orderservice.workspace.WorkspaceService.DocumentView;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Saved screens: any JSON object under a kind and a name, replaced by the next save, within the limits. */
class WorkspaceServiceTest {

	static final JsonMapper JSON = JsonMapper.builder().build();
	final List<WorkspaceDocument> rows = new ArrayList<>();
	WorkspaceService workspace;

	@BeforeEach
	void setUp() {
		WorkspaceDocumentRepository repo = mock(WorkspaceDocumentRepository.class);
		when(repo.findByUserIdAndKindOrderByName(anyLong(), any())).thenAnswer(a -> rows.stream()
				.filter(r -> r.getUserId() == (long) a.getArgument(0) && r.getKind() == a.getArgument(1)).toList());
		when(repo.findByUserIdAndKindAndName(anyLong(), any(), anyString())).thenAnswer(a -> rows.stream()
				.filter(r -> r.getUserId() == (long) a.getArgument(0) && r.getKind() == a.getArgument(1)
						&& r.getName().equals(a.getArgument(2)))
				.findFirst());
		when(repo.countByUserIdAndKind(anyLong(), any())).thenAnswer(a -> rows.stream()
				.filter(r -> r.getUserId() == (long) a.getArgument(0) && r.getKind() == a.getArgument(1)).count());
		when(repo.save(any())).thenAnswer(a -> {
			if (!rows.contains(a.<WorkspaceDocument>getArgument(0))) {
				rows.add(a.getArgument(0));
			}
			return a.getArgument(0);
		});
		doAnswer(a -> rows.remove(a.getArgument(0))).when(repo).delete(any());
		workspace = new WorkspaceService(repo, new WorkspaceProperties(2, DataSize.ofBytes(60)), JSON,
				new MutableClock(Instant.parse("2026-12-26T04:00:00Z"), ZoneId.of("Asia/Kolkata")));
	}

	static JsonNode json(String text) {
		return JSON.readTree(text);
	}

	static void refused(TradingError error, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
		assertThatThrownBy(call).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getError()).isEqualTo(error));
	}

	@Test
	void aSaveIsReadBackAndTheNextOneReplacesIt() {
		workspace.save(7, "layouts", " Morning ", json("{\"dock\":true}"));
		workspace.save(7, "layouts", "Morning", json("{\"dock\":false}"));
		workspace.save(7, "drawings", "NSE:M&M", json("{\"lines\":[]}"));

		assertThat(workspace.list(7, "layouts")).singleElement().extracting(DocumentView::name).isEqualTo("Morning");
		assertThat(workspace.find(7, "layouts", "Morning").orElseThrow().body().path("dock").asBoolean(true)).isFalse();
		assertThat(workspace.find(7, "drawings", "NSE:M&M")).isPresent();
		assertThat(workspace.list(8, "layouts")).as("another user's").isEmpty();
		workspace.delete(7, "layouts", "Morning");
		assertThat(workspace.find(7, "layouts", "Morning")).isEmpty();
	}

	@Test
	void onlyObjectsUnderKnownKindsAndPlainNamesWithinTheLimits() {
		refused(TradingError.WORKSPACE_NOT_FOUND, () -> workspace.list(7, "secrets"));
		refused(TradingError.INVALID_REQUEST, () -> workspace.save(7, "layouts", "a/b", json("{}")));
		refused(TradingError.INVALID_REQUEST, () -> workspace.save(7, "layouts", "A", json("[1]")));
		refused(TradingError.WORKSPACE_LIMIT,
				() -> workspace.save(7, "layouts", "A", json("{\"text\":\"" + "x".repeat(60) + "\"}")));
		workspace.save(7, "layouts", "A", json("{}"));
		workspace.save(7, "layouts", "B", json("{}"));
		refused(TradingError.WORKSPACE_LIMIT, () -> workspace.save(7, "layouts", "C", json("{}")));
		workspace.save(7, "chart-templates", "C", json("{}")); // each kind has its own room
	}
}
