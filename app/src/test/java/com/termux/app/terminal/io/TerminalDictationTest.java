package com.termux.app.terminal.io;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class TerminalDictationTest {
    @Test public void preservesUnicodeAndDoesNotSendReturnOrTerminalControls() {
        assertEquals("Hola, 世界 👋 segundo plano", TerminalDictation.prepare("Hola, 世界 👋\r\nsegundo\tplano\u001b\u0003"));
        assertEquals("uno dos tres", TerminalDictation.prepare("uno\u2028dos\u2029tres"));
        assertEquals("", TerminalDictation.prepare("\t\u001b\u0085\n\u00a0"));
    }
}
