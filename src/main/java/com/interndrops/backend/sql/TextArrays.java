package com.interndrops.backend.sql;

import java.sql.Array;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

public final class TextArrays {

	private TextArrays() {
	}

	// Enums are stored by name, which is what their toString returns.
	public static List<String> names(Collection<?> values) {
		return values.stream().map(Object::toString).toList();
	}

	public static Array textArray(Connection connection, Collection<?> values) throws SQLException {
		return connection.createArrayOf("text", names(values).toArray());
	}

	public static List<String> strings(ResultSet row, String column) throws SQLException {
		Array array = row.getArray(column);
		return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
	}
}
