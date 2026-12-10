package com.termux.app.terminal.io;

import android.content.Context;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertFalse;

/** Keyboard composition smoke test (no speech service or mic required). */
@RunWith(AndroidJUnit4.class)
public class TerminalDictationInstrumentedTest {
    @Test public void editorExposesOrdinaryTextAndRetainsImeCompositionForReview() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            View content = LayoutInflater.from(context).inflate(R.layout.dialog_terminal_dictation, null);
            EditText input = content.findViewById(R.id.terminal_dictation_text);
            EditorInfo info = new EditorInfo();
            InputConnection ime = input.onCreateInputConnection(info);
            assertNotNull(ime);
            assertEquals(InputType.TYPE_CLASS_TEXT, info.inputType & InputType.TYPE_MASK_CLASS);
            assertEquals(InputType.TYPE_TEXT_VARIATION_NORMAL, info.inputType & InputType.TYPE_MASK_VARIATION);
            assertFalse(input.isSaveEnabled());
            ime.setComposingText("hola", 1);
            ime.commitText("Hola, mundo", 1);
            assertEquals("Hola, mundo", input.getText().toString());
        });
    }
}
