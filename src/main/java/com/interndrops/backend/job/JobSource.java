package com.interndrops.backend.job;

import java.util.List;

public interface JobSource {

	List<Job> fetch();
}
