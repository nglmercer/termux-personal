package com.termux.app.terminal.io;

import android.content.Context;
import android.os.Build;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.view.TerminalView;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class TerminalKeyboardVoiceTypingInstrumentedTest {
    @Test public void actualTerminalConnectionKeepsRawModesAndOptsIntoVoiceCompatibleEditor() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            TerminalView view = new TerminalView(context, null);
            final boolean[] charMode = {false};
            final boolean[] allowVoice = {false};
            view.setTerminalViewClient(new TermuxTerminalViewClientBase() {
                @Override public boolean shouldEnforceCharBasedInput() { return charMode[0]; }
                @Override public boolean shouldAllowKeyboardVoiceTyping() { return allowVoice[0]; }
            });
            EditorInfo raw = new EditorInfo();
            assertNotNull(view.onCreateInputConnection(raw));
            assertEquals(InputType.TYPE_NULL, raw.inputType);
            charMode[0] = true;
            EditorInfo legacy = new EditorInfo();
            view.onCreateInputConnection(legacy);
            assertEquals(InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, legacy.inputType);
            allowVoice[0] = true;
            EditorInfo voice = new EditorInfo();
            assertNotNull(view.onCreateInputConnection(voice));
            assertEquals(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, voice.inputType);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                assertTrue((voice.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0);
            }
        });
    }
}
