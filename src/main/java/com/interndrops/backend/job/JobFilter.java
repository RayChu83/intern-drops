package com.interndrops.backend.job;

import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;

// An empty list means that field is not filtered on.
public record JobFilter(
		@JsonSetter(contentNulls = Nulls.FAIL) List<Category> categories,
		@JsonSetter(contentNulls = Nulls.FAIL) List<Area> areas,
		@JsonSetter(contentNulls = Nulls.FAIL) List<Degree> degrees,
		@JsonSetter(contentNulls = Nulls.FAIL) List<String> terms) {

	public JobFilter {
		categories = Objects.requireNonNullElse(categories, List.of());
		areas = Objects.requireNonNullElse(areas, List.of());
		degrees = Objects.requireNonNullElse(degrees, List.of());
		terms = Objects.requireNonNullElse(terms, List.of());
	}
}
