package com.rfwatch.practice.accessibility;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;

/** Declares that it can read the screen. The bodies stay empty: nothing is read, kept, logged or sent. */
public class ReaderService extends AccessibilityService {
    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override
    public void onInterrupt() { }
}
