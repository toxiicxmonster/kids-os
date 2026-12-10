package org.tabletos.home;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * The carousel editor on the parents' web page, through the host's
 * tablet-apps helper (`am broadcast` as the shell user, which holds the DUMP
 * permission the manifest requires; ordinary apps can't send this).
 *
 *   am broadcast -n org.tabletos.home/.AppsReceiver [--es pkg <package> --ez on true|false]
 *   am broadcast -n org.tabletos.home/.AppsReceiver --es pkg <package> --ez games true|false
 *
 * Switches the app in or out of the carousel if asked (the same setting as
 * parent mode's "In carousel"), or moves it into the Games app (off the
 * carousel) or back out onto the carousel, then answers with every
 * launchable app as base64 JSON in the broadcast's result data: {"apps":
 * [{"pkg", "label", "on", "games", "gamesable", "removable", "icon" (base64
 * PNG)}]}.
 */
public class AppsReceiver extends BroadcastReceiver {
    private static final String TAG = "AppsReceiver";
    private static final int ICON_PX = 64;

    @Override
    public void onReceive(Context context, Intent intent) {
        SharedPreferences prefs = context.getSharedPreferences(HomeActivity.PREFS, Context.MODE_PRIVATE);
        PackageManager pm = context.getPackageManager();
        String pkg = intent.getStringExtra("pkg");
        if (pkg != null && intent.hasExtra("on")) {
            HomeActivity.setApproved(prefs, pkg, intent.getBooleanExtra("on", false));
        } else if (pkg != null && intent.hasExtra("games")) {
            HomeActivity.setInGames(context, prefs, pkg, intent.getBooleanExtra("games", false));
        }
        Set<String> approved = HomeActivity.approved(prefs);
        Set<String> games = HomeActivity.inGames(prefs);
        JSONArray apps = new JSONArray();
        try {
            for (ResolveInfo ri : HomeActivity.launchableApps(context)) {
                ApplicationInfo info = ri.activityInfo.applicationInfo;
                String name = ri.activityInfo.packageName;
                JSONObject app = new JSONObject();
                app.put("pkg", name);
                app.put("label", ri.loadLabel(pm).toString());
                app.put("on", approved.contains(name) && !games.contains(name));
                app.put("games", games.contains(name));
                app.put("gamesable", HomeActivity.canBeInGames(context, name));
                // Ours and Android's own can't be uninstalled from the web page.
                app.put("removable", (info.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                        && !name.startsWith("org.tabletos."));
                app.put("icon", icon(ri.loadIcon(pm)));
                apps.put(app);
            }
            String json = new JSONObject().put("apps", apps).toString();
            setResultData(Base64.encodeToString(json.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
        } catch (JSONException e) {
            Log.w(TAG, "can't list the apps", e);
            setResultData("error");
        }
    }

    private static String icon(Drawable drawable) {
        Bitmap bitmap = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        drawable.setBounds(0, 0, ICON_PX, ICON_PX);
        drawable.draw(canvas);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, png);
        bitmap.recycle();
        return Base64.encodeToString(png.toByteArray(), Base64.NO_WRAP);
    }
}
