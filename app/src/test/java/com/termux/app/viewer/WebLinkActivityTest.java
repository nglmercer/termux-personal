package com.termux.app.viewer;

import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;

import androidx.preference.PreferenceManager;

import com.termux.app.compat.AndroidUrlLauncher;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class WebLinkActivityTest {
    private static final String URL = "https://example.invalid/path?token=fixture";

    @Test public void defaultsToAndroidAndSendsRemoteHttpToTheBrowser() {
        try (ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity source = controller.get();
            assertEquals(AndroidUrlLauncher.Status.DISPATCHED_UNCONFIRMED, WebLinkActivity.openFromUserAction(source, URL));
            Intent external = shadowOf(source).getNextStartedActivity();
            assertEquals(Intent.ACTION_VIEW, external.getAction());
            assertEquals(URL, external.getDataString());

            PreferenceManager.getDefaultSharedPreferences(source).edit().putString(WebLinkActivity.MODE_KEY, "embedded").apply();
            String remote = "http://example.invalid:8324/";
            assertEquals(AndroidUrlLauncher.Status.DISPATCHED_UNCONFIRMED, WebLinkActivity.openFromUserAction(source, remote));
            assertEquals(remote, shadowOf(source).getNextStartedActivity().getDataString());
            assertEquals(AndroidUrlLauncher.Status.INVALID_URI, WebLinkActivity.openFromUserAction(source, "file:///private"));
            assertNull(shadowOf(source).getNextStartedActivity());
        }
    }

    @Test public void loopbackPreviewOffersTheBrowserWhenIsolationIsUnavailable() {
        try (ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity source = controller.get();
            PreferenceManager.getDefaultSharedPreferences(source).edit().putString(WebLinkActivity.MODE_KEY, "embedded").apply();
            String local = "http://[::1]:8324/path?token=fixture";
            assertEquals(AndroidUrlLauncher.Status.DISPATCHED_UNCONFIRMED, WebLinkActivity.openFromUserAction(source, local));
            Intent embedded = shadowOf(source).getNextStartedActivity();
            assertEquals(WebLinkActivity.class.getName(), embedded.getComponent().getClassName());
            assertNull(embedded.getData());
            assertFalse(embedded.getExtras().toString().contains(local));
            try (ActivityController<WebLinkActivity> viewer = Robolectric.buildActivity(WebLinkActivity.class, embedded).setup()) {
                ViewGroup content = viewer.get().findViewById(android.R.id.content);
                ViewGroup preview = (ViewGroup) content.getChildAt(0);
                assertEquals(1, preview.getChildCount()); // Robolectric has no isolated Chromium profile.
                ViewGroup bar = (ViewGroup) preview.getChildAt(0);
                ((Button) bar.getChildAt(0)).performClick();
                assertEquals(local, shadowOf(viewer.get()).getNextStartedActivity().getDataString());
            }
        }
    }

    @Test public void explicitOptInStartsTheWebViewWithoutPuttingTheAddressInTheIntent() {
        try (ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity source = controller.get();
            PreferenceManager.getDefaultSharedPreferences(source).edit().putString(WebLinkActivity.MODE_KEY, "embedded").apply();
            assertEquals(AndroidUrlLauncher.Status.DISPATCHED_UNCONFIRMED, WebLinkActivity.openFromUserAction(source, URL));
            Intent embedded = shadowOf(source).getNextStartedActivity();
            assertEquals(WebLinkActivity.class.getName(), embedded.getComponent().getClassName());
            assertNull(embedded.getData());
            assertFalse(embedded.getExtras().toString().contains(URL));

            try (ActivityController<WebLinkActivity> viewer = Robolectric.buildActivity(WebLinkActivity.class, embedded).setup()) {
                ViewGroup content = viewer.get().findViewById(android.R.id.content);
                WebView webView = (WebView) ((ViewGroup) content.getChildAt(0)).getChildAt(1);
                assertEquals(URL, shadowOf(webView).getLastLoadedUrl());
                assertFalse(webView.getSettings().getAllowFileAccess());
                assertFalse(webView.getSettings().getAllowContentAccess());
            }
        }
    }
}
