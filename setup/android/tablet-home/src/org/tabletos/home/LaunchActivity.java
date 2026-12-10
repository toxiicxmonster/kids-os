package org.tabletos.home;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.Log;

/**
 * The Games app opens one of the apps the parents moved into it through here
 * (an invisible activity; our own apps only, by a signature permission), so
 * it goes the same way as a tap on the home screen: only an app that's really
 * in the Games app, the parents' history, and the floating 🏠 over it.
 *
 *   startActivity(new Intent().setClassName("org.tabletos.home",
 *       "org.tabletos.home.LaunchActivity").putExtra("pkg", pkg))
 */
public class LaunchActivity extends Activity {
    private static final String TAG = "TabletHomeLaunch";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String pkg = getIntent().getStringExtra("pkg");
        SharedPreferences prefs = getSharedPreferences(HomeActivity.PREFS, MODE_PRIVATE);
        Intent intent = pkg == null ? null : getPackageManager().getLaunchIntentForPackage(pkg);
        // (Tablet time: Tablet Home's own check pulls the moon over any app.)
        if (intent != null && HomeActivity.inGames(prefs).contains(pkg)) {
            try {
                Themes.report(getPackageManager().getApplicationLabel(
                        getPackageManager().getApplicationInfo(pkg, 0)).toString());
            } catch (PackageManager.NameNotFoundException e) {
                Themes.report(pkg);
            }
            try {
                startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                if (!HomeActivity.HAS_OWN_HOME_BUTTON.contains(pkg)) {
                    HomeBubble.show(this, v -> HomeBubble.goHome(this));
                }
            } catch (Exception e) {
                Log.w(TAG, "can't launch " + pkg, e);
            }
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
