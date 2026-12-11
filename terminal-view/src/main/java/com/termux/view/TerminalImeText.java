package com.termux.view;

/** Distinguish a text batch from a single key in opt-in keyboard text mode. */
final class TerminalImeText {
    private TerminalImeText() { }

    /** Null means a single key: preserve Return, Ctrl and other regular terminal key behavior. */
    static String asLiteralBatch(CharSequence text) {
        if (Character.codePointCount(text, 0, text.length()) <= 1) return null;

        StringBuilder result = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t' || c == '\u2028' || c == '\u2029') {
                if (c != '\r' || i + 1 == text.length() || text.charAt(i + 1) != '\n') result.append(' ');
            } else if (!Character.isISOControl(c)) {
                result.append(c);
            }
        }
        return result.toString();
    }
}
