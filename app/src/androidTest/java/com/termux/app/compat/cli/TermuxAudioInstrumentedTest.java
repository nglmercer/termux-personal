package com.termux.app.compat.cli;

import android.Manifest;
import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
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
        File helper = new File(context.getFilesDir(), "compat-v2/termux-audio-v5");
        assertTrue(helper.canExecute());

        File scratch = new File(context.getCacheDir(), "audio-" + java.util.UUID.randomUUID());
        assertTrue(scratch.mkdir());
        try {
            File prefix = new File(scratch, "prefix");
            File runtime = new File(scratch, "termux-audio");
            assertQuietStatus(helper, scratch, prefix);
            assertFalse(runtime.exists());

            File bin = new File(prefix, "bin");
            assertTrue(bin.mkdirs());
            android.system.Os.mkdir(runtime.getPath(), 0700);
            android.system.Os.chmod(runtime.getPath(), 0700);
            for (String command : new String[]{"pactl", "pulseaudio", "timeout"}) {
                executable(bin, command, "exit 99\n");
            }
            // Android's shell closes fd 9 unless the flock invocation forwards it.
            executable(bin, "flock", "test -e /proc/$$/fd/9\n");
            assertQuietStatus(helper, scratch, prefix);
            assertTrue(new File(runtime, "lock").isFile());
        } finally {
            deleteTree(scratch);
        }
    }

    private static void assertQuietStatus(File helper, File scratch, File prefix) throws Exception {
        ProcessBuilder builder = new ProcessBuilder("/system/bin/sh", helper.getPath(), "status")
            .redirectErrorStream(true);
        builder.environment().put("TERMUX_APP__FILES_DIR", scratch.getPath());
        builder.environment().put("PREFIX", prefix.getPath());
        builder.environment().put("PATH", "/system/bin");
        Process child = builder.start();
        try (InputStream input = child.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[256];
            for (int read; (read = input.read(buffer)) != -1; ) output.write(buffer, 0, read);
            String result = new String(output.toByteArray(), StandardCharsets.UTF_8);
            assertEquals(result, 0, child.waitFor());
            assertEquals("output=off\nmicrophone=off\n", result);
        } finally {
            child.destroy();
        }
    }

    private static void executable(File dir, String name, String body) throws Exception {
        File file = new File(dir, name);
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(("#!/system/bin/sh\n" + body).getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(file.setExecutable(true, true));
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        assertTrue(file.delete());
    }
}
