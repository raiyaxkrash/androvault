package com.digma.androvault;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class PackageTracker {
    private static final String PREF = "androvault_pkgs";

    private PackageTracker() {}

    public static String normalizeName(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT)
                .replaceAll("\\[.*?\\]", " ")
                .replaceAll("[^a-zа-яё0-9]+", "")
                .trim();
    }

    public static void saveMapping(Context ctx, String slug, String pkgName, String title, String version) {
        if (slug == null || slug.isEmpty() || pkgName == null || pkgName.isEmpty()) return;
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        try {
            JSONObject rec = new JSONObject();
            rec.put("pkg", pkgName);
            rec.put("title", title == null ? "" : title);
            rec.put("ver", version == null ? "" : version);
            sp.edit().putString("slug_" + slug, rec.toString()).apply();
        } catch (Exception ignored) {}
    }

    public static JSONObject collectInstalledState(Context ctx) {
        JSONObject out = new JSONObject();
        JSONObject byPkg = new JSONObject();
        JSONObject byNormLabel = new JSONObject();
        JSONObject bySlug = new JSONObject();
        JSONArray installedApps = new JSONArray();

        PackageManager pm = ctx.getPackageManager();
        Map<String, PackageInfo> pkgMap = new HashMap<>();

        try {
            List<PackageInfo> pkgs = pm.getInstalledPackages(0);
            for (PackageInfo pi : pkgs) {
                if (pi.applicationInfo == null) continue;
                pkgMap.put(pi.packageName, pi);
                boolean isSys = (pi.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                boolean isUpdSys = (pi.applicationInfo.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                if (isSys && !isUpdSys) continue;

                String label = String.valueOf(pi.applicationInfo.loadLabel(pm));
                String ver = pi.versionName != null ? pi.versionName : "";
                JSONObject item = new JSONObject();
                item.put("pkg", pi.packageName);
                item.put("label", label);
                item.put("ver", ver);
                installedApps.put(item);
                byPkg.put(pi.packageName, item);

                String norm = normalizeName(label);
                if (norm.length() >= 3 && !byNormLabel.has(norm)) {
                    byNormLabel.put(norm, item);
                }
            }
        } catch (Exception ignored) {}

        // Match explicitly recorded AndroVault installs
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        for (Map.Entry<String, ?> entry : sp.getAll().entrySet()) {
            if (!entry.getKey().startsWith("slug_")) continue;
            String slug = entry.getKey().substring(5);
            try {
                JSONObject rec = new JSONObject(String.valueOf(entry.getValue()));
                String pkg = rec.optString("pkg");
                PackageInfo live = pkgMap.get(pkg);
                if (live != null) {
                    JSONObject st = new JSONObject();
                    st.put("pkg", pkg);
                    st.put("ver", live.versionName != null ? live.versionName : rec.optString("ver"));
                    st.put("savedVer", rec.optString("ver"));
                    bySlug.put(slug, st);
                }
            } catch (Exception ignored) {}
        }

        try {
            out.put("bySlug", bySlug);
            out.put("byNormLabel", byNormLabel);
            out.put("installed", installedApps);
            out.put("count", installedApps.length());
        } catch (Exception ignored) {}
        return out;
    }

    public static String extractApkPackage(Context ctx, String apkPath) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageArchiveInfo(apkPath, 0);
            if (pi != null) return pi.packageName;
        } catch (Exception ignored) {}
        return "";
    }
}
