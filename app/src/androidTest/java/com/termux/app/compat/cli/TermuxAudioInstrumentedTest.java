package com.termux.app.compat.cli;

import android.Manifest;
import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Android packaging and quiet-start smoke test; does not enable or record a microphone. */
@RunWith(AndroidJUnit4.class)
public class TermuxAudioInstrumentedTest {
    @Test(timeout = 15000) public void appDeclaresMicAndInstallsOptInAudioHelper() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue(context.getPackageManager().getPermissionInfo(Manifest.permission.RECORD_AUDIO, 0)
            .name.equals(Manifest.permission.RECORD_AUDIO));
        String[] permissions = context.getPackageManager().getPackageInfo(context.getPackageName(),
            android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions;
        assertTrue(java.util.Arrays.asList(permissions).contains(Manifest.permission.RECORD_AUDIO));
        assertEquals(WebCommandShim.Status.READY, WebCommandShim.ensureAudio(context));
        File helper = new File(context.getFilesDir(), "compat-v2/termux-audio-v2");
        assertTrue(helper.canExecute());

        File scratch = new File(context.getCacheDir(), "audio-" + java.util.UUID.randomUUID());
        assertTrue(scratch.mkdir());
        try {
            ProcessBuilder builder = new ProcessBuilder("/system/bin/sh", helper.getPath(), "status")
                .redirectErrorStream(true);
            builder.environment().put("TERMUX_APP__FILES_DIR", scratch.getPath());
            builder.environment().put("PREFIX", new File(scratch, "missing-prefix").getPath());
            Process child = builder.start();
            try (InputStream input = child.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[256];
                for (int read; (read = input.read(buffer)) != -1; ) output.write(buffer, 0, read);
                assertEquals(0, child.waitFor());
                assertEquals("output=off\nmicrophone=off\n", new String(output.toByteArray(), StandardCharsets.UTF_8));
                assertFalse(new File(scratch, "termux-audio").exists());
            } finally {
                child.destroy();
            }
        } finally {
            assertTrue(scratch.delete());
        }
    }
}
