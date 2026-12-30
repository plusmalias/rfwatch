package com.rfwatch.practice.address;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

public class MainActivity extends Activity {
    /**
     * One address from the bundled stalkerware list (SpyX), so the check has something to find in this app's code.
     * It is only text: nothing opens it, and the app has no internet access.
     */
    static String listedAddress = "https://spyx.com/";

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        TextView text = new TextView(this);
        text.setPadding(48, 96, 48, 48);
        text.setText("An RF Watch practice app. It asks for access and does nothing with it. For an emulator only.");
        setContentView(text);
    }
}
