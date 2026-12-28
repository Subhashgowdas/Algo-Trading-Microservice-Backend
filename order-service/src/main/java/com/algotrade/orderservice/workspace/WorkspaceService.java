package com.algotrade.orderservice.workspace;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a user's screens keep on the server, so they look the same on every computer: preferences, layouts, chart
 * templates and drawings. The content is the screens' own (any JSON object); nothing here acts on it. Saving a
 * name again replaces it.
 */
@Service
public class WorkspaceService {

	private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N} :&_.,()+\\-]{1,80}");

	/** @param body as the screen saved it */
	public record DocumentView(String name, JsonNode body, Instant updatedAt) {}

	private final WorkspaceDocumentRepository documents;
	private final WorkspaceProperties limits;
	private final JsonMapper json;
	private final Clock clock;

	public WorkspaceService(WorkspaceDocumentRepository documents, WorkspaceProperties limits, JsonMapper json,
			Clock clock) {
		this.documents = documents;
		this.limits = limits;
		this.json = json;
		this.clock = clock;
	}

	/** Every document of the kind, by name. */
	@Transactional(readOnly = true)
	public List<DocumentView> list(long userId, String kind) {
		return documents.findByUserIdAndKindOrderByName(userId, kind(kind)).stream().map(this::view).toList();
	}

	@Transactional(readOnly = true)
	public Optional<DocumentView> find(long userId, String kind, String name) {
		return documents.findByUserIdAndKindAndName(userId, kind(kind), name(name)).map(this::view);
	}

	@Transactional
	public DocumentView save(long userId, String kindPath, String rawName, JsonNode body) {
		DocumentKind kind = kind(kindPath);
		String name = name(rawName);
		if (body == null || !body.isObject()) {
			throw new TradingException(TradingError.INVALID_REQUEST, "Send a JSON object.");
		}
		String text = body.toString();
		if (text.getBytes(StandardCharsets.UTF_8).length > limits.maxSize().toBytes()) {
			throw new TradingException(TradingError.WORKSPACE_LIMIT,
					"That is more than the " + limits.maxSize().toKilobytes() + " KB one saved item may take.");
		}
		WorkspaceDocument document = documents.findByUserIdAndKindAndName(userId, kind, name).orElse(null);
		if (document == null) {
			if (documents.countByUserIdAndKind(userId, kind) >= limits.maxDocuments()) {
				throw new TradingException(TradingError.WORKSPACE_LIMIT,
						"You can keep up to " + limits.maxDocuments() + " of these; delete one first.");
			}
			document = new WorkspaceDocument(userId, kind, name);
		}
		document.write(text, clock.instant());
		return view(documents.save(document));
	}

	@Transactional
	public void delete(long userId, String kind, String name) {
		documents.findByUserIdAndKindAndName(userId, kind(kind), name(name)).ifPresent(documents::delete);
	}

	private DocumentView view(WorkspaceDocument document) {
		return new DocumentView(document.getName(), json.readTree(document.getBody()), document.getUpdatedAt());
	}

	private static DocumentKind kind(String path) {
		return DocumentKind.ofPath(path).orElseThrow(
				() -> new TradingException(TradingError.WORKSPACE_NOT_FOUND, "Nothing is kept under " + path + "."));
	}

	private static String name(String raw) {
		String name = raw == null ? "" : raw.trim();
		if (!NAME.matcher(name).matches()) {
			throw new TradingException(TradingError.INVALID_REQUEST,
					"A name is 1 to 80 letters, digits, spaces or : & _ . , ( ) + - .");
		}
		return name;
	}
}
