package com.rfwatch.practice.hidden;

import android.app.Activity;
import android.content.ComponentName;
import android.content.pm.PackageManager;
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
        // The one thing it does: switch its own icon off.
        getPackageManager().setComponentEnabledSetting(new ComponentName(this, getPackageName() + ".Icon"),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
    }
}
