package com.algotrade.news.sources;

/** A source did not answer, refused, or sent something else than expected. The message is shown to users and never has an address or a key in it. */
public class SourceException extends RuntimeException {

	public SourceException(String message) {
		super(message);
	}

	public SourceException(String message, Throwable cause) {
		super(message, cause);
	}
}
