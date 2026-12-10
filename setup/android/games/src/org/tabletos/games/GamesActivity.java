package org.tabletos.games;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.drawable.Drawable;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.animation.OvershootInterpolator;
import android.webkit.CookieManager;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Games: web games the parents approved (bluey.tv's, CBeebies', Nick Jr.'s and
 * LEGO's free games), and apps the parents moved in here from the home screen.
 *
 *  - kid: big picture tiles, the apps first; a tap on an app opens it (through
 *    Tablet Home, which checks it and floats its 🏠 over it); a tap on a web
 *    game opens it full-screen. Each game is
 *    locked to its own site: links elsewhere, pop-ups, downloads, dialogs and
 *    anything loaded from another site are refused, so there's no way out but
 *    the 🏠 button (back to the games; 🏠 there goes home).
 *  - parent mode: just says where the games are chosen.
 *
 * The list comes from the host's bridge (192.168.240.1:8766); the parents add
 * games on the Movies & TV web page's Games tab.
 */
public class GamesActivity extends Activity {
    private static final String TAG = "TabletGames";
    private static final String BRIDGE = "http://192.168.240.1:8766/api";
    private static final String MODE_PROP = "persist.waydroid.tablet_mode";
    private static final int NAVY = Color.rgb(0x0d, 0x47, 0xa1);

    private final ExecutorService io = Executors.newFixedThreadPool(4);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private ImageView background;
    private FrameLayout grid;
    private FrameLayout player;
    private WebView web;
    private View fullscreenView;
    private String gameHost;
    /** Where the game lives on its site: pages outside it (bluey.tv's shop, say) are refused. */
    private String gamePath;
    /** Other sites the game's files come from (its maker's), never pages. */
    private List<String> gameSites = new ArrayList<>();

    private SoundPool sounds;
    private int popSound;
    /** The apps moved in here, as last shown (so a change on the web page shows on return). */
    private List<String> appsShown = new ArrayList<>();
    private static final Uri GAMES_APPS = Uri.parse("content://org.tabletos.home.games/apps");

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sounds = new SoundPool.Builder().setMaxStreams(2).setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA).build()).build();
        popSound = sounds.load(this, R.raw.pop, 1);
    }

    @Override
    protected void onResume() {
        super.onResume();
        showSystemBars(readParentMode());
        if (readParentMode()) {
            closeGame();
            showParent();
        } else if (root == null || (player == null && !installedApps().equals(appsShown))) {
            showKid();
        } else if (web != null) {
            web.onResume();
            web.resumeTimers();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (web != null) {
            // Nothing plays behind the home screen.
            web.onPause();
            web.pauseTimers();
        }
    }

    @Override
    protected void onDestroy() {
        closeGame();
        super.onDestroy();
        io.shutdownNow();
    }

    @Override
    public void onBackPressed() {
        if (player != null) {
            closeGame();
        } else {
            finish();
        }
    }

    private void inBackground(Runnable work) {
        if (!io.isShutdown()) {
            try {
                io.execute(work);
            } catch (java.util.concurrent.RejectedExecutionException e) {
                // closed in between: nothing to do
            }
        }
    }

    /** A toddler needs to see and hear that a tap worked: squash-and-bounce plus a pop. */
    private void tapFeedback(View v, Runnable then) {
        sounds.play(popSound, 1f, 1f, 1, 0, 1f);
        v.animate().scaleX(0.88f).scaleY(0.88f).setDuration(90).withEndAction(() ->
                v.animate().scaleX(1f).scaleY(1f).setDuration(220)
                        .setInterpolator(new OvershootInterpolator(3f))
                        .withEndAction(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                then.run();
                            }
                        }).start()).start();
    }

    // ---- kid screen: the games ------------------------------------------------------------

    private void showKid() {
        root = new FrameLayout(this);
        background = new ImageView(this);
        background.setImageResource(R.drawable.sky);
        background.setScaleType(ImageView.ScaleType.CENTER_CROP);
        root.addView(background, fill());
        grid = new FrameLayout(this);
        root.addView(grid, fill());
        TextView wait = text("Getting the games…", 36, Color.WHITE);
        wait.setGravity(Gravity.CENTER);
        wait.setShadowLayer(8, 0, 2, Color.argb(160, 0, 0, 0));
        grid.addView(wait, fill());
        root.addView(homeButton("🏠", "Home", this::finish));
        setContentView(root);

        List<String> apps = installedApps();
        appsShown = apps;
        call("/games", result -> {
            if (result == null && apps.isEmpty()) {
                wait.setText("The games aren't answering.\nTap 🏠 and try again.");
                return;
            }
            if (result != null) {
                int theme = getResources().getIdentifier("theme_" + result.optString("theme", "sky"),
                        "drawable", getPackageName());
                if (theme != 0) {
                    background.setImageResource(theme);
                }
            }
            JSONArray games = result == null ? null : result.optJSONArray("games");
            if (games == null) {
                games = new JSONArray();  // the bridge didn't answer: the apps still work
            }
            if (games.length() == 0 && apps.isEmpty()) {
                wait.setText("No games yet.\nA grown-up adds them on the web page.");
                return;
            }
            grid.removeAllViews();
            buildGrid(games, apps);
        });
    }

    /**
     * The apps the parents moved in here (Tablet Home's list) that are
     * installed and can be opened, A to Z. Empty if Tablet Home can't say.
     */
    private List<String> installedApps() {
        List<String> apps = new ArrayList<>();
        PackageManager pm = getPackageManager();
        try (Cursor c = getContentResolver().query(GAMES_APPS, null, null, null, null)) {
            while (c != null && c.moveToNext()) {
                String pkg = c.getString(0);
                if (pm.getLaunchIntentForPackage(pkg) != null) {
                    apps.add(pkg);
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "can't read the apps moved in here", e);
        }
        apps.sort((a, b) -> label(a).compareToIgnoreCase(label(b)));
        return apps;
    }

    private String label(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }

    /** Through Tablet Home: it checks the app is in here, notes it, and puts the 🏠 over it. */
    private void openApp(String pkg) {
        try {
            startActivity(new Intent().setClassName("org.tabletos.home", "org.tabletos.home.LaunchActivity")
                    .putExtra("pkg", pkg));
        } catch (RuntimeException e) {
            Log.w(TAG, "can't open " + pkg, e);
        }
    }

    /** A tile: a picture box (16:9) with the name under it. */
    private LinearLayout tile(ImageView pic, String name, int picW) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable card = new GradientDrawable();
        card.setColor(Color.WHITE);
        card.setCornerRadius(dp(32));
        tile.setBackground(card);
        tile.setPadding(dp(10), dp(10), dp(10), dp(14));
        tile.setElevation(dp(8));
        GradientDrawable picBg = new GradientDrawable();
        picBg.setColor(Color.rgb(0xe3, 0xf2, 0xfd));
        picBg.setCornerRadius(dp(24));
        pic.setBackground(picBg);
        pic.setClipToOutline(true);
        tile.addView(pic, new LinearLayout.LayoutParams(picW, picW * 9 / 16));
        TextView title = text(name, 24, Color.rgb(0x33, 0x33, 0x33));
        title.setGravity(Gravity.CENTER);
        title.setMaxLines(2);
        title.setPadding(0, dp(10), 0, 0);
        tile.addView(title, new LinearLayout.LayoutParams(picW, ViewGroup.LayoutParams.WRAP_CONTENT));
        return tile;
    }

    private void buildGrid(JSONArray games, List<String> apps) {
        int count = apps.size() + games.length();
        int columns = count <= 4 ? Math.max(2, count) : 3;
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int side = dp(40);
        int gap = dp(28);
        int right = side + dp(ScrollRail.WIDTH_DP + 24);
        int left = side + dp(96);  // clear of the 🏠 button
        int tileW = (screenW - left - right - (columns - 1) * gap) / columns;
        int picW = tileW - dp(20);

        ScrollView scroller = new ScrollView(this);
        scroller.setVerticalScrollBarEnabled(false);
        scroller.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(left, dp(48), right, dp(48));
        scroller.addView(rows);
        LinearLayout row = null;
        for (int i = 0; i < count; i++) {
            if (i % columns == 0) {
                row = new LinearLayout(this);
                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rowLp.bottomMargin = gap;
                rows.addView(row, rowLp);
            }
            ImageView pic = new ImageView(this);
            LinearLayout tile;
            if (i < apps.size()) {
                // An app: its icon in the middle of the picture box.
                String pkg = apps.get(i);
                pic.setScaleType(ImageView.ScaleType.FIT_CENTER);
                int pad = picW / 8;
                pic.setPadding(pad, pad / 2, pad, pad / 2);
                try {
                    Drawable icon = getPackageManager().getApplicationIcon(pkg);
                    pic.setImageDrawable(icon);
                } catch (PackageManager.NameNotFoundException e) {
                    pic.setImageResource(R.mipmap.ic_launcher);
                }
                tile = tile(pic, label(pkg), picW);
                tile.setOnClickListener(v -> tapFeedback(v, () -> openApp(pkg)));
            } else {
                JSONObject g = games.optJSONObject(i - apps.size());
                pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
                tile = tile(pic, g.optString("title"), picW);
                if (g.optBoolean("picture")) {
                    loadThumb(g.optString("id"), pic, picW);
                } else {
                    pic.setScaleType(ImageView.ScaleType.CENTER);
                    pic.setImageResource(R.mipmap.ic_launcher);
                }
                String url = g.optString("url");
                String name = g.optString("title");
                List<String> sites = new ArrayList<>();
                JSONArray more = g.optJSONArray("sites");
                for (int k = 0; more != null && k < more.length(); k++) {
                    sites.add(more.optString(k));
                }
                tile.setOnClickListener(v -> tapFeedback(v, () -> openGame(url, name, sites)));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(tileW, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = i % columns == 0 ? 0 : gap;
            row.addView(tile, lp);
        }

        FrameLayout box = new FrameLayout(this);
        box.addView(scroller, fill());
        FrameLayout.LayoutParams railLp = new FrameLayout.LayoutParams(
                dp(ScrollRail.WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        railLp.setMargins(0, dp(24), dp(24), dp(24));
        box.addView(new ScrollRail(this, scroller, NAVY, this::tapFeedback), railLp);
        grid.addView(box, fill());
    }

    // ---- playing a game: a locked-down web view -----------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private void openGame(String url, String title, List<String> sites) {
        if (player != null) {
            return;
        }
        Uri uri = Uri.parse(url);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null) {
            return;
        }
        gameHost = uri.getHost();
        String path = uri.getPath() == null ? "/" : uri.getPath();
        gamePath = path;  // "/bluey-keepy-uppy/", "/blu-library-src"
        gameSites = new ArrayList<>(sites);  // nick.com's games: "nick.com", "paramount.tech"
        report(title);

        player = new FrameLayout(this);
        player.setBackgroundColor(Color.BLACK);
        player.setElevation(dp(40));  // over the tiles and their 🏠
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setGeolocationEnabled(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setTextZoom(100);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
        web.setLongClickable(false);
        web.setOnLongClickListener(v -> true);  // no text selection or "save image"
        web.setHapticFeedbackEnabled(false);
        web.setDownloadListener((u, agent, disposition, mime, length) -> { });
        web.setWebViewClient(new LockedClient());
        web.setWebChromeClient(new QuietChrome());
        player.addView(web, fill());
        player.addView(homeButton("🏠", "Back to the games", this::closeGame));
        root.addView(player, fill());
        web.loadUrl(url);
    }

    private void closeGame() {
        if (fullscreenView != null && player != null) {
            player.removeView(fullscreenView);
            fullscreenView = null;
        }
        if (web != null) {
            web.stopLoading();
            web.loadUrl("about:blank");
            web.onPause();
            ((ViewGroup) web.getParent()).removeView(web);
            web.destroy();
            web = null;
        }
        if (player != null && root != null) {
            root.removeView(player);
        }
        player = null;
        gameHost = null;
        gamePath = null;
        gameSites = new ArrayList<>();
    }

    /** The game's own site, or one of its subdomains: nothing else. */
    private boolean onGameSite(Uri u) {
        String host = u.getHost();
        String scheme = u.getScheme();
        if ("data".equals(scheme) || "blob".equals(scheme) || "about".equals(scheme)) {
            return true;
        }
        return gameHost != null && host != null && "https".equals(scheme)
                && (host.equals(gameHost) || host.endsWith("." + gameHost));
    }

    /** For the game's pictures, sounds and scripts: its site, or one its maker also uses. */
    private boolean gameMayLoad(Uri u) {
        if (onGameSite(u)) {
            return true;
        }
        String host = u.getHost();
        if (host == null || !"https".equals(u.getScheme())) {
            return false;
        }
        for (String site : gameSites) {
            if (!site.isEmpty() && (host.equals(site) || host.endsWith("." + site))) {
                return true;
            }
        }
        return false;
    }

    private class LockedClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            // Pages: only the game's own (its site, under its path). Its pictures,
            // sounds and scripts may come from anywhere on its site.
            Uri u = request.getUrl();
            String p = u.getPath() == null ? "/" : u.getPath();
            boolean ok = onGameSite(u) && ("data".equals(u.getScheme()) || "blob".equals(u.getScheme())
                    || "about".equals(u.getScheme()) || gamePath == null || p.startsWith(gamePath));
            if (!ok) {
                Log.i(TAG, "kept in the game: " + request.getUrl().getHost());
            }
            return !ok;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            if (gameMayLoad(request.getUrl())) {
                return null;
            }
            // Ads, trackers, other sites: nothing.
            Log.i(TAG, "blocked " + request.getUrl().getHost());
            return new WebResourceResponse("text/plain", "utf-8", 403, "Blocked", null,
                    new ByteArrayInputStream(new byte[0]));
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame() && player != null) {
                TextView oops = text("The game won't start.\nIs the internet on? Tap 🏠.", 34, Color.WHITE);
                oops.setGravity(Gravity.CENTER);
                oops.setBackgroundColor(Color.rgb(0x0d, 0x47, 0xa1));
                oops.setElevation(dp(2));
                player.addView(oops, 1, fill());
            }
        }
    }

    /** Full-screen requests honored; pop-ups, dialogs and permission asks refused. */
    private class QuietChrome extends WebChromeClient {
        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (player == null) {
                callback.onCustomViewHidden();
                return;
            }
            fullscreenView = view;
            player.addView(view, 1, fill());
        }

        @Override
        public void onHideCustomView() {
            if (player != null && fullscreenView != null) {
                player.removeView(fullscreenView);
            }
            fullscreenView = null;
        }

        @Override
        public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
            result.cancel();
            return true;
        }

        @Override
        public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
            result.cancel();
            return true;
        }

        @Override
        public boolean onJsPrompt(WebView view, String url, String message, String def, JsPromptResult result) {
            result.cancel();
            return true;
        }

        @Override
        public boolean onJsBeforeUnload(WebView view, String url, String message, JsResult result) {
            result.confirm();
            return true;
        }

        @Override
        public void onPermissionRequest(PermissionRequest request) {
            request.deny();
        }
    }

    // ---- bridge calls -------------------------------------------------------------------

    private interface Done<T> {
        void on(T result);
    }

    private static byte[] request(String method, String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(BRIDGE + path).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(5000);
        c.setReadTimeout(60000);  // a picture is downloaded the first time
        int code = c.getResponseCode();
        try (InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; in != null && (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
            }
            if (code >= 400) {
                throw new IOException("HTTP " + code + ": " + out);
            }
            return out.toByteArray();
        }
    }

    private void call(String path, Done<JSONObject> done) {
        inBackground(() -> {
            JSONObject result = null;
            try {
                result = new JSONObject(new String(request("GET", path), "UTF-8"));
            } catch (Exception e) {
                Log.w(TAG, "GET " + path + " failed", e);
            }
            JSONObject r = result;
            ui.post(() -> done.on(r));
        });
    }

    private void loadThumb(String id, ImageView into, int width) {
        inBackground(() -> {
            try {
                byte[] data = request("GET", "/game-thumb/" + id);
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = Math.max(1, bounds.outWidth / Math.max(1, width));
                Bitmap pic = BitmapFactory.decodeByteArray(data, 0, data.length, o);
                ui.post(() -> into.setImageBitmap(pic));
            } catch (Exception e) {
                Log.w(TAG, "picture " + id, e);
            }
        });
    }

    /** For the parents' history: which game was opened. */
    private void report(String title) {
        inBackground(() -> {
            try {
                request("POST", "/activity?title=" + URLEncoder.encode("Games: " + title, "UTF-8"));
            } catch (Exception e) {
                Log.w(TAG, "can't report " + title, e);
            }
        });
    }

    // ---- parent mode ------------------------------------------------------------------

    private void showParent() {
        root = null;
        grid = null;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(32), dp(32), dp(32), dp(32));
        box.setBackgroundColor(Color.rgb(0xf5, 0xf5, 0xf5));
        TextView title = text("Games", 32, Color.BLACK);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);
        box.addView(text("Choose the games from a phone or computer on the home Wi-Fi: open the "
                + "Movies & TV web page (its address is in Movies & TV setup) and go to Lists → Games. "
                + "Each game is locked to its own site, and the games need the internet. "
                + "Apps can be moved in here too, off the home screen: Lists → Apps, \"In Games\".",
                20, Color.DKGRAY));
        setContentView(box);
    }

    // ---- helpers ------------------------------------------------------------------------

    private TextView homeButton(String glyph, String name, Runnable action) {
        int size = dp(88);
        TextView v = new TextView(this);
        v.setText(glyph);
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * 0.45f);
        v.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Color.WHITE);
        circle.setStroke(dp(5), NAVY);
        v.setBackground(circle);
        v.setElevation(dp(10));
        v.setContentDescription(name);
        v.setOnClickListener(b -> tapFeedback(b, action));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.START);
        lp.setMargins(dp(20), dp(20), 0, 0);
        v.setLayoutParams(lp);
        return v;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private static boolean readParentMode() {
        try {
            Class<?> props = Class.forName("android.os.SystemProperties");
            Method get = props.getMethod("get", String.class);
            return "parent".equals(get.invoke(null, MODE_PROP));
        } catch (Exception e) {
            return false;
        }
    }

    private void showSystemBars(boolean show) {
        Window window = getWindow();
        window.setDecorFitsSystemWindows(show);
        WindowInsetsController insets = window.getInsetsController();
        if (insets == null) {
            return;
        }
        if (show) {
            insets.show(WindowInsets.Type.systemBars());
        } else {
            insets.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            insets.hide(WindowInsets.Type.systemBars());
        }
    }

    private static FrameLayout.LayoutParams fill() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
