package com.github.tvbox.osc.player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Parses the user-configurable IJK option keys in the "category|name" format. */
final class IJKOptionParser {

    static final class Option {
        final int category;
        final String name;
        final String value;

        Option(int category, String name, String value) {
            this.category = category;
            this.name = name;
            this.value = value;
        }
    }

    private IJKOptionParser() {
    }

    /**
     * Invalid entries are ignored instead of aborting player initialization.
     * IJK defines option categories 1 (format), 2 (codec), 3 (sws), and 4 (player).
     */
    static List<Option> parse(Map<String, String> options) {
        if (options == null || options.isEmpty()) {
            return Collections.emptyList();
        }
        List<Option> parsed = new ArrayList<>(options.size());
        for (Map.Entry<String, String> entry : options.entrySet()) {
            Option option = parse(entry.getKey(), entry.getValue());
            if (option != null) {
                parsed.add(option);
            }
        }
        return parsed;
    }

    static boolean hasOption(Map<String, String> options, String name) {
        if (name == null || options == null || options.isEmpty()) {
            return false;
        }
        for (Map.Entry<String, String> entry : options.entrySet()) {
            Option option = parse(entry.getKey(), entry.getValue());
            if (option != null && name.equals(option.name)) {
                return true;
            }
        }
        return false;
    }

    private static Option parse(String key, String value) {
        if (key == null || value == null || value.trim().isEmpty()) {
            return null;
        }
        String[] parts = key.split("\\|", -1);
        if (parts.length != 2) {
            return null;
        }
        String categoryText = parts[0].trim();
        String name = parts[1].trim();
        if (categoryText.isEmpty() || name.isEmpty()) {
            return null;
        }
        try {
            int category = Integer.parseInt(categoryText);
            if (category < 1 || category > 4) {
                return null;
            }
            return new Option(category, name, value);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
