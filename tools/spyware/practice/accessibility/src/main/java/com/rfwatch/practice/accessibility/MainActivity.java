package com.rfwatch.practice.accessibility;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        TextView text = new TextView(this);
        text.setPadding(48, 96, 48, 48);
        text.setText("An RF Watch practice app. It asks for access and does nothing with it. For an emulator only.");
        setContentView(text);
    }
}
