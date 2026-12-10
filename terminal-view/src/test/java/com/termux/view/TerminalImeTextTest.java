package com.termux.view;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class TerminalImeTextTest {
    @Test public void preservesUnicodeAndDoesNotExecuteDictatedLines() {
        assertEquals("Hola, 世界 👋 segunda línea", TerminalImeText.asLiteralBatch("Hola, 世界 👋\r\nsegunda\tlínea\u001b\u0003"));
        assertEquals("uno dos tres", TerminalImeText.asLiteralBatch("uno\u2028dos\u2029tres"));
    }

    @Test public void leavesIndividualKeysAndCodePointsToTerminal() {
        assertNull(TerminalImeText.asLiteralBatch("\n"));
        assertNull(TerminalImeText.asLiteralBatch("x"));
        assertNull(TerminalImeText.asLiteralBatch("👋"));
    }
}
