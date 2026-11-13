package com.cityvehicles.importer;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

/**
 * Zero-dependency HJSON-to-JSON converter for importing VehiclesPlus ({@code .hjson}) configurations.
 * Supports both multi-line HJSON blocks and inline {@code { key: val, key2: val2 }} objects/arrays,
 * {@code #} and {@code //} line comments, {@code /* ... * /} block comments, unquoted keys, and unquoted strings.
 */
public final class HjsonConverter {

    private HjsonConverter() {}

    public static JsonElement parseHjson(String hjsonText) {
        String json = toJson(hjsonText);
        return JsonParser.parseString(json);
    }

    public static String toJson(String hjson) {
        if (hjson == null || hjson.isBlank()) {
            return "{}";
        }
        String stripped = stripComments(hjson);
        String expanded = expandInlineDelimiters(stripped);
        String[] lines = expanded.split("\r?\n");
        List<String> tokens = new ArrayList<>(lines.length);

        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;

            if (line.endsWith(",")) {
                line = line.substring(0, line.length() - 1).trim();
                if (line.isEmpty()) continue;
            }

            int colonIdx = findUnquotedColon(line);
            if (colonIdx > 0) {
                String keyPart = line.substring(0, colonIdx).trim();
                String valPart = line.substring(colonIdx + 1).trim();

                if (!keyPart.startsWith("\"")) {
                    keyPart = "\"" + keyPart.replace("\"", "\\\"") + "\"";
                }
                if (valPart.isEmpty()) {
                    tokens.add(keyPart + ":");
                } else {
                    tokens.add(keyPart + ": " + normalizeValuePart(valPart));
                }
            } else {
                tokens.add(normalizeStandalonePart(line));
            }
        }

        // Merge "key:" with next line if next line is "{" or "["
        List<String> merged = new ArrayList<>(tokens.size());
        for (int i = 0; i < tokens.size(); i++) {
            String curr = tokens.get(i);
            if (curr.endsWith(":") && i + 1 < tokens.size()) {
                String next = tokens.get(i + 1);
                if (next.equals("{") || next.equals("[")) {
                    merged.add(curr + " " + next);
                    i++;
                    continue;
                } else {
                    merged.add(curr + " null");
                    continue;
                }
            }
            merged.add(curr);
        }

        StringBuilder out = new StringBuilder();
        for (int i = 0; i < merged.size(); i++) {
            String curr = merged.get(i);
            out.append(curr);
            if (i + 1 < merged.size()) {
                String next = merged.get(i + 1);
                boolean currOpens = curr.endsWith("{") || curr.endsWith("[") || curr.endsWith(":");
                boolean nextCloses = next.startsWith("}") || next.startsWith("]");
                if (!currOpens && !nextCloses && !curr.endsWith(",")) {
                    out.append(",");
                }
            }
            out.append("\n");
        }
        return out.toString();
    }

    /**
     * Splits unquoted '{', '}', '[', ']', and ',' onto clean newline boundaries so inline
     * HJSON objects like {@code { sound: tank.idle, volume: 1.0 }} parse identically to multi-line HJSON.
     */
    private static String expandInlineDelimiters(String src) {
        StringBuilder sb = new StringBuilder(src.length() + 128);
        boolean inQuotes = false;
        for (int i = 0; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '"' && (i == 0 || src.charAt(i - 1) != '\\')) {
                inQuotes = !inQuotes;
                sb.append(c);
                continue;
            }
            if (!inQuotes) {
                if (c == '{' || c == '[') {
                    sb.append('\n').append(c).append('\n');
                    continue;
                }
                if (c == '}' || c == ']') {
                    sb.append('\n').append(c).append('\n');
                    continue;
                }
                if (c == ',') {
                    sb.append(",\n");
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static String stripComments(String src) {
        StringBuilder sb = new StringBuilder(src.length());
        boolean inString = false;
        int len = src.length();
        for (int i = 0; i < len; i++) {
            char c = src.charAt(i);
            if (c == '"' && (i == 0 || src.charAt(i - 1) != '\\')) {
                inString = !inString;
                sb.append(c);
                continue;
            }
            if (!inString) {
                if (c == '#') {
                    while (i < len && src.charAt(i) != '\n') i++;
                    sb.append('\n');
                    continue;
                }
                if (c == '/' && i + 1 < len && src.charAt(i + 1) == '/') {
                    while (i < len && src.charAt(i) != '\n') i++;
                    sb.append('\n');
                    continue;
                }
                if (c == '/' && i + 1 < len && src.charAt(i + 1) == '*') {
                    i += 2;
                    while (i + 1 < len && !(src.charAt(i) == '*' && src.charAt(i + 1) == '/')) {
                        i++;
                    }
                    i++;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static int findUnquotedColon(String line) {
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"' && (i == 0 || line.charAt(i - 1) != '\\')) {
                inQuotes = !inQuotes;
            } else if (!inQuotes && c == ':') {
                return i;
            }
        }
        return -1;
    }

    private static String normalizeValuePart(String val) {
        if (val.isEmpty()) return "null";
        if (val.equals("{") || val.equals("[") || val.equals("{}") || val.equals("[]")) {
            return val;
        }
        if (val.startsWith("\"") && val.endsWith("\"")) {
            return val;
        }
        if (val.equalsIgnoreCase("true") || val.equalsIgnoreCase("false") || val.equalsIgnoreCase("null")) {
            return val.toLowerCase();
        }
        if (isNumeric(val)) {
            return val;
        }
        return "\"" + val.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String normalizeStandalonePart(String line) {
        if (line.equals("{") || line.equals("}") || line.equals("[") || line.equals("]")) {
            return line;
        }
        return normalizeValuePart(line);
    }

    private static boolean isNumeric(String s) {
        try {
            Double.parseDouble(s);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
