package org.wwss.msm.ui.terminal;

import java.util.ArrayList;
import java.util.List;

/** Splits one REPL input line into a command name and arguments (double quotes group words). */
public final class CommandParser {
    public record ParsedCommand(String name, List<String> args) {
        public String arg(int index, String fallback) {
            return index < args.size() ? args.get(index) : fallback;
        }
    }

    private CommandParser() {
    }

    public static ParsedCommand parse(String line) {
        List<String> tokens = new ArrayList<>();
        if (line != null) {
            StringBuilder current = new StringBuilder();
            boolean inQuotes = false;
            boolean hasToken = false;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == '"') {
                    inQuotes = !inQuotes;
                    hasToken = true;
                } else if (Character.isWhitespace(c) && !inQuotes) {
                    if (hasToken) {
                        tokens.add(current.toString());
                        current.setLength(0);
                        hasToken = false;
                    }
                } else {
                    current.append(c);
                    hasToken = true;
                }
            }
            if (hasToken) {
                tokens.add(current.toString());
            }
        }
        if (tokens.isEmpty()) {
            return new ParsedCommand("", List.of());
        }
        return new ParsedCommand(tokens.get(0).toLowerCase(),
                List.copyOf(tokens.subList(1, tokens.size())));
    }
}
