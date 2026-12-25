package com.algotrade.email.template;

import java.util.Map;

/**
 * An email the service itself sends, declared as a bean: the template it uses and example values for
 * every name that template may use. A stored template is filled with them before it is saved, so an
 * edit that would break the real email is refused; the preview and the test email show them too.
 */
public record EmailTemplateType(String code, Map<String, ?> sample) {

	public EmailTemplateType {
		sample = Map.copyOf(sample);
	}
}
