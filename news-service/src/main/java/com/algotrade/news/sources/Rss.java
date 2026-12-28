package com.algotrade.news.sources;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import org.springframework.web.util.HtmlUtils;

/** The entries of an RSS feed. Nothing outside the feed is ever loaded (no DTDs, no external entities). */
public final class Rss {

	/** All as the feed writes them, in plain text; empty when the entry has none. */
	public record Item(String title, String link, String description, String published) {}

	private static final XMLInputFactory XML = factory();
	private static final Set<String> FIELDS = Set.of("title", "link", "description", "pubDate");

	private Rss() {}

	public static List<Item> items(byte[] feed) {
		try {
			XMLStreamReader xml = XML.createXMLStreamReader(new ByteArrayInputStream(feed));
			List<Item> items = new ArrayList<>();
			while (xml.hasNext()) {
				if (xml.next() == XMLStreamConstants.START_ELEMENT && xml.getLocalName().equals("item")) {
					items.add(item(xml));
				}
			}
			return items;
		} catch (XMLStreamException e) {
			throw new SourceException("Not a readable feed", e);
		}
	}

	private static Item item(XMLStreamReader xml) throws XMLStreamException {
		String title = "";
		String link = "";
		String description = "";
		String published = "";
		while (xml.next() != XMLStreamConstants.END_ELEMENT || !xml.getLocalName().equals("item")) {
			if (!xml.isStartElement() || xml.getPrefix() != null && !xml.getPrefix().isEmpty() || !FIELDS.contains(xml.getLocalName())) {
				continue;
			}
			switch (xml.getLocalName()) {
				case "title" -> title = plain(xml.getElementText());
				case "link" -> link = xml.getElementText().strip();
				case "description" -> description = plain(xml.getElementText());
				default -> published = xml.getElementText().strip();
			}
		}
		return new Item(title, link, description, published);
	}

	/** Without tags, entities and runs of blanks. */
	static String plain(String text) {
		return HtmlUtils.htmlUnescape(text.replaceAll("<[^>]*>", " ")).replaceAll("[\\s\\u00A0]+", " ").strip();
	}

	private static XMLInputFactory factory() {
		XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
		factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
		factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
		factory.setProperty(XMLInputFactory.IS_COALESCING, true);
		return factory;
	}
}
