package com.interndrops.backend.job;

import java.util.List;
import java.util.function.Consumer;

public interface JobSource {

	String name();

	void fetch(Consumer<List<Job>> save);
}
