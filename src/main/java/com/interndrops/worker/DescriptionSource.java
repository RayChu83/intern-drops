package com.interndrops.worker;

import java.util.Locale;

public enum DescriptionSource {
	GREENHOUSE, RIPPLING, LABELED, PAGE_TEXT, BROWSER, NONE;

	public String dbValue() {
		return name().toLowerCase(Locale.ROOT);
	}
}
