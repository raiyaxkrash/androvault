package com.digma.androvault;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public class MainActivity extends Activity {
    private WebView webView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService netPool = Executors.newCachedThreadPool();
    private DownloadInstallManager dlManager;
    private static final String PREFS = "androvault_prefs";

    private final BroadcastReceiver installReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!DownloadInstallManager.ACTION_INSTALL_RESULT.equals(intent.getAction())) return;
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(confirm);
                }
            } else {
                String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                dlManager.onSystemInstallCallback(status, msg);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        dlManager = new DownloadInstallManager(this, state -> {
            callJs("__onDownloadState", state.toString());
            if ("done".equals(state.optString("status"))) {
                JSONObject pkgs = PackageTracker.collectInstalledState(MainActivity.this);
                callJs("__onInstalledState", pkgs.toString());
            }
        });

        IntentFilter filter = new IntentFilter(DownloadInstallManager.ACTION_INSTALL_RESULT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(installReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(installReceiver, filter);
        }

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#07080A"));
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setLoadsImagesAutomatically(true);
        ws.setAllowFileAccess(true);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);
        ws.setBuiltInZoomControls(false);
        ws.setDisplayZoomControls(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);

        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);
        webView.addJavascriptInterface(new VaultBridge(), "VaultBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                pushSafeTop();
            }
        });

        setContentView(webView);
        applyEdgeToEdge();
        webView.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            netPool.submit(() -> {
                JSONObject pkgs = PackageTracker.collectInstalledState(MainActivity.this);
                callJs("__onInstalledState", pkgs.toString());
            });
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null) {
            webView.evaluateJavascript("window.__handleAndroidBack ? window.__handleAndroidBack() : false", value -> {
                if (!"true".equals(value)) {
                    finish();
                }
            });
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { unregisterReceiver(installReceiver); } catch (Exception ignored) {}
        netPool.shutdownNow();
    }

    private void applyEdgeToEdge() {
        Window w = getWindow();
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
            if (w.peekDecorView() != null) {
                WindowInsetsController ctrl = w.getInsetsController();
                if (ctrl != null) {
                    ctrl.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS);
                    ctrl.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
                }
            }
        }
    }

    private void pushSafeTop() {
        int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        int px = resId > 0 ? getResources().getDimensionPixelSize(resId) : 0;
        float density = getResources().getDisplayMetrics().density;
        int dp = Math.round(px / Math.max(1f, density));
        mainHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript("document.documentElement.style.setProperty('--safe-top','" + dp + "px')", null);
            }
        });
    }

    private void callJs(String fn, String payload) {
        mainHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript("window." + fn + "(" + JSONObject.quote(payload) + ")", null);
            }
        });
    }

    private static boolean isNewerVersion(String remote, String local) {
        if (remote == null || local == null) return false;
        String r = remote.replaceAll("^[^0-9]+", "").replaceAll("\\s*\\(.*?\\)", "").trim();
        String l = local.replaceAll("^[^0-9]+", "").replaceAll("\\s*\\(.*?\\)", "").trim();
        if (r.isEmpty() || l.isEmpty()) return false;
        String[] rp = r.split("[^0-9]+");
        String[] lp = l.split("[^0-9]+");
        int len = Math.max(rp.length, lp.length);
        for (int i = 0; i < len; i++) {
            int rv = i < rp.length && !rp[i].isEmpty() ? parseIntSafe(rp[i]) : 0;
            int lv = i < lp.length && !lp[i].isEmpty() ? parseIntSafe(lp[i]) : 0;
            if (rv > lv) return true;
            if (rv < lv) return false;
        }
        return false;
    }

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(s); } catch (Exception e) { return 0; }
    }

    public class VaultBridge {
        @JavascriptInterface
        public void loadCatalog(final String tab, final String query, final int page, final String callbackName) {
            loadCatalogFiltered(tab, query, "", 0, 0, page, callbackName);
        }

        @JavascriptInterface
        public void loadCatalogFiltered(final String tab, final String query, final String sort,
                                        final int categoryId, final int modType, final int page, final String callbackName) {
            netPool.submit(() -> {
                try {
                    JSONObject res = AndroeedParser.fetchCatalog(tab, query, sort, categoryId, modType, page);
                    res.put("ok", true);
                    callJs(callbackName, res.toString());
                } catch (Exception e) {
                    try {
                        JSONObject err = new JSONObject();
                        err.put("ok", false);
                        err.put("error", e.getMessage() != null ? e.getMessage() : "Ошибка загрузки каталога");
                        callJs(callbackName, err.toString());
                    } catch (Exception ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void loadDetail(final String slug, final String callbackName) {
            netPool.submit(() -> {
                try {
                    JSONObject res = AndroeedParser.fetchAppDetail(slug);
                    res.put("ok", true);
                    callJs(callbackName, res.toString());
                } catch (Exception e) {
                    try {
                        JSONObject err = new JSONObject();
                        err.put("ok", false);
                        err.put("error", e.getMessage() != null ? e.getMessage() : "Ошибка загрузки страницы игры");
                        callJs(callbackName, err.toString());
                    } catch (Exception ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void checkUpdates(final String candidatesJson, final String callbackName) {
            netPool.submit(() -> {
                ExecutorService pool = Executors.newFixedThreadPool(4);
                try {
                    JSONArray cand = new JSONArray(candidatesJson);
                    int limit = Math.min(cand.length(), 15);
                    List<Callable<JSONObject>> tasks = new ArrayList<>();
                    for (int i = 0; i < limit; i++) {
                        final JSONObject c = cand.getJSONObject(i);
                        tasks.add(() -> {
                            String slug = c.optString("slug");
                            String localVer = c.optString("installedVer");
                            JSONObject d = AndroeedParser.fetchAppDetail(slug);
                            JSONArray builds = d.optJSONArray("builds");
                            if (builds == null || builds.length() == 0) return null;
                            JSONObject b0 = builds.getJSONObject(0);
                            String remoteVer = b0.optString("version");
                            if (!isNewerVersion(remoteVer, localVer)) return null;
                            JSONObject upd = new JSONObject();
                            upd.put("slug", slug);
                            upd.put("title", d.optString("title"));
                            upd.put("icon", d.optString("icon"));
                            upd.put("poster", d.optString("poster"));
                            upd.put("pkg", c.optString("pkg"));
                            upd.put("installedVer", localVer);
                            upd.put("latestVer", remoteVer);
                            upd.put("size", b0.optString("size"));
                            upd.put("downloadId", b0.optString("downloadId"));
                            return upd;
                        });
                    }
                    List<Future<JSONObject>> futures = pool.invokeAll(tasks);
                    JSONArray updates = new JSONArray();
                    for (Future<JSONObject> f : futures) {
                        try {
                            JSONObject u = f.get();
                            if (u != null) updates.put(u);
                        } catch (Exception ignored) {}
                    }
                    JSONObject out = new JSONObject();
                    out.put("ok", true);
                    out.put("updates", updates);
                    callJs(callbackName, out.toString());
                } catch (Exception e) {
                    try {
                        JSONObject err = new JSONObject();
                        err.put("ok", false);
                        err.put("error", e.getMessage() != null ? e.getMessage() : "Ошибка проверки обновлений");
                        callJs(callbackName, err.toString());
                    } catch (Exception ignored) {}
                } finally {
                    pool.shutdownNow();
                }
            });
        }

        @JavascriptInterface
        public void checkEnvironment(final String callbackName) {
            netPool.submit(() -> {
                try {
                    JSONObject env = new JSONObject();
                    env.put("root", RootHelper.checkRoot());
                    env.put("rootAuto", getRootAutoInstall());
                    env.put("packages", PackageTracker.collectInstalledState(MainActivity.this));
                    callJs(callbackName, env.toString());
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void getInstalledState(final String callbackName) {
            netPool.submit(() -> {
                JSONObject pkgs = PackageTracker.collectInstalledState(MainActivity.this);
                callJs(callbackName, pkgs.toString());
            });
        }

        @JavascriptInterface
        public void startInstall(String slug, String title, String icon, String downloadId, String version) {
            dlManager.enqueue(slug, title, icon, downloadId, version, getRootAutoInstall());
        }

        @JavascriptInterface
        public void retryReplaceSignature() {
            dlManager.retryReplaceSignature();
        }

        @JavascriptInterface
        public void cancelInstall() {
            dlManager.cancel();
        }

        @JavascriptInterface
        public boolean launchPackage(String pkg) {
            try {
                Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
                if (i != null) {
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    return true;
                }
            } catch (Exception ignored) {}
            return false;
        }

        @JavascriptInterface
        public boolean getRootAutoInstall() {
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
            return sp.getBoolean("root_auto", true);
        }

        @JavascriptInterface
        public void setRootAutoInstall(boolean enabled) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("root_auto", enabled).apply();
        }

        @JavascriptInterface
        public void openExternal(String url) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception ignored) {}
        }
    }
}
