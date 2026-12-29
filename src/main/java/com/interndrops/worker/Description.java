package com.interndrops.worker;

/** The text is null exactly when the source is NONE. */
public record Description(String text, DescriptionSource source) {

	public static final Description NONE = new Description(null, DescriptionSource.NONE);

	public Description {
		if ((text == null) != (source == DescriptionSource.NONE)) {
			throw new IllegalArgumentException("A description needs a source, and only a description has one");
		}
	}
}
