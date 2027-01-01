package com.interndrops.backend.user;

import java.time.YearMonth;
import java.util.List;

import com.interndrops.backend.job.Area;
import com.interndrops.backend.job.Category;
import com.interndrops.backend.job.Degree;

public record Preferences(List<Category> categories, List<Area> areas, List<String> terms, List<Degree> degrees,
		List<CompanySize> companySizes, YearMonth graduationDate) {
}
