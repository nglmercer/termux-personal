package com.termux.app.terminal.io;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Build;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

import com.termux.R;
import com.termux.terminal.TerminalSession;

/** A normal Android text editor for IMEs, separate from the raw terminal input connection. */
public final class TerminalDictation {
    private TerminalDictation() { }

    public static void show(Context context, TerminalSession session) {
        View view = LayoutInflater.from(context).inflate(R.layout.dialog_terminal_dictation, null);
        EditText input = view.findViewById(R.id.terminal_dictation_text);
        AlertDialog dialog = new AlertDialog.Builder(context)
            .setTitle(R.string.action_terminal_dictation)
            .setView(view)
            .setPositiveButton(R.string.terminal_dictation_insert, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            input.setImeOptions(input.getImeOptions() | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        }
        input.requestFocus();
        Window window = dialog.getWindow();
        if (window != null) window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.setOnShowListener(ignored -> {
            // Only this button writes to the PTY. A keyboard action or an IME
            // composition update must never submit the text or press Return.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
                String content = prepare(input.getText());
                if (content.isEmpty()) {
                    input.setError(context.getString(R.string.terminal_dictation_empty));
                    return;
                }
                // Use the session from when the editor was opened, not the
                // currently selected session (which may have changed).
                if (!session.isRunning() || session.getEmulator() == null ||
                    !session.getEmulator().tryPaste(content)) {
                    input.setError(context.getString(R.string.terminal_dictation_session_unavailable));
                    return;
                }
                dialog.dismiss();
            });
        });
        dialog.show();
    }

    /**
     * Dictation is literal single-line text. Never turn a newline or a
     * control character from the keyboard into a terminal keypress.
     */
    static String prepare(CharSequence input) {
        StringBuilder line = new StringBuilder(input.length());
        boolean hasText = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t' || c == '\u2028' || c == '\u2029') {
                if (c != '\r' || i + 1 == input.length() || input.charAt(i + 1) != '\n') line.append(' ');
            } else if (!Character.isISOControl(c)) {
                line.append(c);
                if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) hasText = true;
            }
        }
        return hasText ? line.toString() : "";
    }
}
