package com.eboard.defect;

import android.content.Intent;
import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;

import com.eboard.defect.common.Prefs;
import com.eboard.defect.realwear.RealWearActivity;
import com.eboard.defect.display.DisplayActivity;

/**
 * First screen. The same APK runs on both devices; on first launch you choose:
 *   "RealWear mode" on the RealWear (say the button text), "Display mode" on the display.
 * The choice is remembered.
 */
public class LauncherActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Prefs prefs = new Prefs(this);
        String role = prefs.role();
        if (Prefs.ROLE_REALWEAR.equals(role)) {
            open(RealWearActivity.class);
            return;
        }
        if (Prefs.ROLE_DISPLAY.equals(role)) {
            open(DisplayActivity.class);
            return;
        }

        setContentView(R.layout.activity_launcher);
        findViewById(R.id.btnRealWear).setOnClickListener(v -> {
            prefs.setRole(Prefs.ROLE_REALWEAR);
            open(RealWearActivity.class);
        });
        findViewById(R.id.btnDisplay).setOnClickListener(v -> {
            prefs.setRole(Prefs.ROLE_DISPLAY);
            open(DisplayActivity.class);
        });
    }

    private void open(Class<?> cls) {
        startActivity(new Intent(this, cls));
        finish();
    }
}
