package com.anode.workflow.util;

/** String helpers used by the engine (execution path names are dot-separated). */
public final class Strings {

    private Strings() {}

    /** Number of occurrences of {@code c} in {@code s}. */
    public static int count(String s, char c) {
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == c) {
                count++;
            }
        }
        return count;
    }

    /**
     * Index of the {@code occurrence}-th (1-based) {@code c} in {@code s}, counting from the start,
     * or -1 if there are fewer occurrences.
     */
    public static int indexOf(String s, char c, int occurrence) {
        int index = -1;
        for (int n = 0; n < occurrence; n++) {
            index = s.indexOf(c, index + 1);
            if (index == -1) {
                return -1;
            }
        }
        return index;
    }

    /** True if {@code s} is null or only whitespace. */
    public static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
