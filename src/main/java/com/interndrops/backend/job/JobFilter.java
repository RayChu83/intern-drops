package com.interndrops.backend.job;

import java.util.List;

// An empty list means that field is not filtered on.
public record JobFilter(List<Category> categories, List<Area> areas, List<Degree> degrees, List<String> terms) {
}
