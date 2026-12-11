import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal JSON. Keeps key order and numbers exactly as written, so launcher_profiles.json round-trips. */
final class Json {
	private final String s;
	private int i;

	private Json(String s) {
		this.s = s;
	}

	static Object parse(String s) {
		Json j = new Json(s);
		j.ws();
		Object v = j.value();
		j.ws();
		if (j.i != s.length()) throw new IllegalArgumentException("bad JSON at " + j.i);
		return v;
	}

	private void ws() {
		while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
	}

	private Object value() {
		char c = s.charAt(i);
		if (c == '{') {
			i++;
			Map<String, Object> m = new LinkedHashMap<>();
			ws();
			if (s.charAt(i) == '}') {
				i++;
				return m;
			}
			while (true) {
				ws();
				String k = string();
				ws();
				expect(':');
				ws();
				m.put(k, value());
				ws();
				if (s.charAt(i) == ',') {
					i++;
					continue;
				}
				expect('}');
				return m;
			}
		}
		if (c == '[') {
			i++;
			List<Object> l = new ArrayList<>();
			ws();
			if (s.charAt(i) == ']') {
				i++;
				return l;
			}
			while (true) {
				ws();
				l.add(value());
				ws();
				if (s.charAt(i) == ',') {
					i++;
					continue;
				}
				expect(']');
				return l;
			}
		}
		if (c == '"') return string();
		if (s.startsWith("true", i)) {
			i += 4;
			return Boolean.TRUE;
		}
		if (s.startsWith("false", i)) {
			i += 5;
			return Boolean.FALSE;
		}
		if (s.startsWith("null", i)) {
			i += 4;
			return null;
		}
		int st = i;
		while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
		if (st == i) throw new IllegalArgumentException("bad JSON at " + i);
		String t = s.substring(st, i);
		return t.matches("-?\\d{1,18}") ? (Number) Long.parseLong(t) : new NumWrap(t);
	}

	private void expect(char c) {
		if (s.charAt(i) != c) throw new IllegalArgumentException("expected '" + c + "' at " + i);
		i++;
	}

	private String string() {
		expect('"');
		StringBuilder b = new StringBuilder();
		while (true) {
			char c = s.charAt(i++);
			if (c == '"') return b.toString();
			if (c != '\\') {
				b.append(c);
				continue;
			}
			char e = s.charAt(i++);
			switch (e) {
				case 'n' -> b.append('\n');
				case 't' -> b.append('\t');
				case 'r' -> b.append('\r');
				case 'b' -> b.append('\b');
				case 'f' -> b.append('\f');
				case 'u' -> {
					b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
					i += 4;
				}
				default -> b.append(e);
			}
		}
	}

	static String quote(String v) {
		StringBuilder b = new StringBuilder("\"");
		for (char c : v.toCharArray()) {
			switch (c) {
				case '"' -> b.append("\\\"");
				case '\\' -> b.append("\\\\");
				case '\n' -> b.append("\\n");
				case '\r' -> b.append("\\r");
				case '\t' -> b.append("\\t");
				default -> {
					if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
					else b.append(c);
				}
			}
		}
		return b.append('"').toString();
	}

	@SuppressWarnings("unchecked")
	static String write(Object v, int indent) {
		String pad = "  ".repeat(indent + 1), end = "  ".repeat(indent);
		if (v == null) return "null";
		if (v instanceof String str) return quote(str);
		if (v instanceof Boolean || v instanceof Number || v instanceof NumWrap) return v.toString();
		if (v instanceof Map<?, ?> m) {
			if (m.isEmpty()) return "{}";
			StringBuilder b = new StringBuilder("{\n");
			int n = 0;
			for (var e : ((Map<String, Object>) m).entrySet()) {
				b.append(pad).append(quote(e.getKey())).append(" : ").append(write(e.getValue(), indent + 1));
				b.append(++n < m.size() ? ",\n" : "\n");
			}
			return b.append(end).append('}').toString();
		}
		List<Object> l = (List<Object>) v;
		if (l.isEmpty()) return "[]";
		StringBuilder b = new StringBuilder("[\n");
		for (int k = 0; k < l.size(); k++) b.append(pad).append(write(l.get(k), indent + 1)).append(k + 1 < l.size() ? ",\n" : "\n");
		return b.append(end).append(']').toString();
	}

	@SuppressWarnings("unchecked")
	static Map<String, Object> obj(Object o) {
		return (Map<String, Object>) o;
	}

	@SuppressWarnings("unchecked")
	static List<Object> list(Object o) {
		return (List<Object>) o;
	}

	static String str(Object o) {
		return o == null ? null : o.toString();
	}

	/** Non-integer numbers, kept exactly as written. */
	record NumWrap(String text) {
		@Override
		public String toString() {
			return text;
		}
	}
}
