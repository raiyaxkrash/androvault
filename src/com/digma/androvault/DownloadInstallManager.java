package com.digma.androvault;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class DownloadInstallManager {
    public static final String ACTION_INSTALL_RESULT = "com.digma.androvault.INSTALL_RESULT";

    public interface Listener {
        void onStateChanged(JSONObject stateJson);
    }

    private final Context ctx;
    private final Listener listener;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private volatile boolean active = false;

    // Staged bundle kept only when signature mismatch recovery is offered
    private volatile String stagedSlug = "";
    private volatile String stagedTitle = "";
    private volatile String stagedIcon = "";
    private volatile String stagedVersion = "";
    private volatile String stagedPkg = "";
    private volatile List<File> stagedApks = new ArrayList<>();
    private volatile File stagedObbDir = null;

    public DownloadInstallManager(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
    }

    public void cancel() {
        cancelled.set(true);
    }

    public boolean isBusy() {
        return active;
    }

    public void clearStaged() {
        stagedSlug = "";
        stagedTitle = "";
        stagedIcon = "";
        stagedVersion = "";
        stagedPkg = "";
        stagedApks = new ArrayList<>();
        stagedObbDir = null;
        cleanupDir(new File(ctx.getCacheDir(), "vault_dl"));
    }

    public void enqueue(final String slug, final String title, final String icon,
                        final String downloadId, final String version, final boolean useRoot) {
        if (active) {
            emit("error", slug, title, icon, 0, "0 МБ/с", "Дождитесь завершения текущей установки", "");
            return;
        }
        cancelled.set(false);
        active = true;

        executor.submit(() -> {
            clearStaged();
            File workDir = new File(ctx.getCacheDir(), "vault_dl");
            workDir.mkdirs();
            boolean keepForRecovery = false;
            try {
                emit("resolving", slug, title, icon, 2, "Поиск CDN...", "Получение прямой ссылки", "");
                String cdnUrl = AndroeedParser.resolveDownloadUrl(downloadId);
                if (cancelled.get()) { onCancel(slug, title, icon); return; }

                String fileName = inferFilename(cdnUrl, slug);
                File downloaded = new File(workDir, fileName);

                HttpURLConnection conn = (HttpURLConnection) new URL(cdnUrl).openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(25000);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)");
                conn.setRequestProperty("Referer", "https://androeed.io/");

                int code = conn.getResponseCode();
                if (code >= 400) throw new Exception("CDN вернул ошибку HTTP " + code);

                long total = conn.getContentLengthLong();
                long read = 0;
                long lastUi = System.currentTimeMillis();
                long speedWinStart = lastUi;
                long speedWinBytes = 0;
                double lastMbps = 0;

                try (InputStream in = new BufferedInputStream(conn.getInputStream(), 32768);
                     FileOutputStream out = new FileOutputStream(downloaded)) {
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (cancelled.get()) {
                            conn.disconnect();
                            onCancel(slug, title, icon);
                            return;
                        }
                        out.write(buf, 0, n);
                        read += n;
                        speedWinBytes += n;

                        long now = System.currentTimeMillis();
                        if (now - lastUi >= 160) {
                            double dt = Math.max(0.1, (now - speedWinStart) / 1000.0);
                            lastMbps = (speedWinBytes / (1024.0 * 1024.0)) / dt;
                            if (now - speedWinStart > 1200) {
                                speedWinStart = now;
                                speedWinBytes = 0;
                            }
                            int pct = total > 0 ? (int) Math.min(99, (read * 100L) / total) : 0;
                            String spd = String.format(java.util.Locale.US, "%.1f МБ/с", lastMbps);
                            emit("downloading", slug, title, icon, pct, spd, "Скачивание файла", "");
                            lastUi = now;
                        }
                    }
                }
                conn.disconnect();

                if (downloaded.length() < 4096) {
                    throw new Exception("Скачанный файл повреждён или пуст (" + downloaded.length() + " байт)");
                }

                boolean isXapkBundle = looksLikeXapkOrSplitBundle(downloaded);
                String detectedPkg = "";
                List<File> installApks = new ArrayList<>();
                File obbRoot = null;

                if (isXapkBundle) {
                    emit("unpacking", slug, title, icon, 100, "Распаковка", "Извлечение APK и кэша OBB", "");
                    File unpackDir = new File(workDir, "unpacked");
                    unpackDir.mkdirs();
                    String obbPkgFromZip = "";

                    try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(downloaded)))) {
                        ZipEntry ze;
                        byte[] zbuf = new byte[32768];
                        while ((ze = zis.getNextEntry()) != null) {
                            if (cancelled.get()) { onCancel(slug, title, icon); return; }
                            if (ze.isDirectory()) continue;
                            String zname = ze.getName().replace('\\', '/');
                            if (zname.contains("..")) continue;
                            File target = new File(unpackDir, zname);
                            if (!target.getCanonicalPath().startsWith(unpackDir.getCanonicalPath())) continue;
                            target.getParentFile().mkdirs();
                            try (FileOutputStream fos = new FileOutputStream(target)) {
                                int zn;
                                while ((zn = zis.read(zbuf)) != -1) fos.write(zbuf, 0, zn);
                            }
                            String lower = zname.toLowerCase();
                            if (lower.endsWith(".apk")) {
                                installApks.add(target);
                                if (detectedPkg.isEmpty()) {
                                    String p = PackageTracker.extractApkPackage(ctx, target.getAbsolutePath());
                                    if (!p.isEmpty()) detectedPkg = p;
                                }
                            } else if (lower.contains("android/obb/")) {
                                int idx = lower.indexOf("android/obb/");
                                String rest = zname.substring(idx + "android/obb/".length());
                                int slash = rest.indexOf('/');
                                if (slash > 0) {
                                    obbPkgFromZip = rest.substring(0, slash);
                                    obbRoot = target.getParentFile();
                                }
                            }
                        }
                    }
                    if (detectedPkg.isEmpty()) detectedPkg = obbPkgFromZip;
                    downloaded.delete();
                } else {
                    detectedPkg = PackageTracker.extractApkPackage(ctx, downloaded.getAbsolutePath());
                    installApks.add(downloaded);
                }

                boolean canRoot = useRoot && RootHelper.checkRoot();
                if (canRoot) {
                    if (obbRoot != null && !detectedPkg.isEmpty()) {
                        emit("installing", slug, title, icon, 100, "Кэш OBB", "Копирование кэша в Android/obb", detectedPkg);
                        RootHelper.CmdResult obbRes = RootHelper.copyObbDir(obbRoot, detectedPkg);
                        if (!obbRes.ok()) throw new Exception("Ошибка копирования OBB: " + obbRes.output);
                    }

                    emit("installing", slug, title, icon, 100, "Root pm",
                            installApks.size() > 1 ? ("Установка (" + installApks.size() + " APK)") : "Тихая установка APK...",
                            detectedPkg);
                    RootHelper.CmdResult installRes = installApks.size() == 1
                            ? RootHelper.installSingleApk(installApks.get(0))
                            : RootHelper.installSplitApks(installApks);

                    if (!installRes.ok()) {
                        String msg = installRes.output;
                        if (msg.startsWith("SIGN_MISMATCH:") && !detectedPkg.isEmpty()) {
                            keepForRecovery = true;
                            stagedSlug = slug;
                            stagedTitle = title;
                            stagedIcon = icon;
                            stagedVersion = version;
                            stagedPkg = detectedPkg;
                            stagedApks = installApks;
                            stagedObbDir = obbRoot;
                            emit("sig_mismatch", slug, title, icon, 100, "Конфликт подписей",
                                    "Нажмите «Заменить подпись» — удалит старую без повторной загрузки", detectedPkg);
                            return;
                        }
                        throw new Exception(msg.replace("SIGN_MISMATCH:", ""));
                    }

                    PackageTracker.saveMapping(ctx, slug, detectedPkg, title, version);
                    emit("done", slug, title, icon, 100, "Готово", "Установлено на планшет", detectedPkg);
                } else {
                    if (obbRoot != null) {
                        throw new Exception("Архив содержит OBB-кэш: включите Root или разрешите доступ в Magisk.");
                    }
                    if (installApks.isEmpty()) {
                        throw new Exception("В пакете не найдены APK файлы.");
                    }
                    emit("installing", slug, title, icon, 100, "Android", "Подтвердите установку в системном окне...", detectedPkg);
                    stagedSlug = slug;
                    stagedTitle = title;
                    stagedIcon = icon;
                    stagedVersion = version;
                    stagedPkg = detectedPkg;
                    installViaAndroidSession(installApks);
                }
            } catch (Exception e) {
                emit("error", slug, title, icon, 0, "Ошибка", e.getMessage() != null ? e.getMessage() : "Сбой установки", "");
            } finally {
                if (!keepForRecovery && obbSafeToClean(stagedSlug, slug)) {
                    cleanupDir(workDir);
                }
                active = false;
            }
        });
    }

    public void retryReplaceSignature() {
        if (active || stagedApks == null || stagedApks.isEmpty() || stagedPkg.isEmpty()) {
            emit("error", stagedSlug, stagedTitle, stagedIcon, 0, "Нет данных", "Кэш сборки уже очищен, запустите загрузку заново", "");
            return;
        }
        active = true;
        final String slug = stagedSlug;
        final String title = stagedTitle;
        final String icon = stagedIcon;
        final String ver = stagedVersion;
        final String pkg = stagedPkg;
        final List<File> apks = new ArrayList<>(stagedApks);
        final File obb = stagedObbDir;

        executor.submit(() -> {
            try {
                emit("installing", slug, title, icon, 100, "Удаление", "Снос старой подписи " + pkg + "...", pkg);
                RootHelper.CmdResult un = RootHelper.uninstallPackage(pkg);
                if (!un.ok()) {
                    throw new Exception("Не удалось удалить старую версию: " + un.output);
                }
                if (obb != null) {
                    RootHelper.CmdResult obbRes = RootHelper.copyObbDir(obb, pkg);
                    if (!obbRes.ok()) throw new Exception("Ошибка OBB: " + obbRes.output);
                }
                emit("installing", slug, title, icon, 100, "Установка", "Ставим новую сборку...", pkg);
                RootHelper.CmdResult res = apks.size() == 1
                        ? RootHelper.installSingleApk(apks.get(0))
                        : RootHelper.installSplitApks(apks);
                if (!res.ok()) {
                    throw new Exception(res.output.replace("SIGN_MISMATCH:", ""));
                }
                PackageTracker.saveMapping(ctx, slug, pkg, title, ver);
                emit("done", slug, title, icon, 100, "Готово", "Установлено с новой подписью", pkg);
            } catch (Exception e) {
                emit("error", slug, title, icon, 0, "Ошибка", e.getMessage() != null ? e.getMessage() : "Сбой замены", "");
            } finally {
                clearStaged();
                active = false;
            }
        });
    }

    public void onSystemInstallCallback(int status, String message) {
        if (status == PackageInstaller.STATUS_SUCCESS) {
            PackageTracker.saveMapping(ctx, stagedSlug, stagedPkg, stagedTitle, stagedVersion);
            emit("done", stagedSlug, stagedTitle, stagedIcon, 100, "Готово", "Установлено через Android", stagedPkg);
            clearStaged();
        } else {
            String msg = (message != null && !message.isEmpty()) ? message : "Отменено или конфликт подписей";
            emit("error", stagedSlug, stagedTitle, stagedIcon, 0, "Отклонено", msg, stagedPkg);
            clearStaged();
        }
    }

    private void installViaAndroidSession(List<File> apks) throws Exception {
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        int sid = pi.createSession(params);
        try (PackageInstaller.Session session = pi.openSession(sid)) {
            byte[] buf = new byte[32768];
            for (int i = 0; i < apks.size(); i++) {
                File f = apks.get(i);
                try (InputStream in = new BufferedInputStream(new FileInputStream(f));
                     OutputStream out = session.openWrite("base_" + i + ".apk", 0, f.length())) {
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    session.fsync(out);
                }
            }
            Intent intent = new Intent(ACTION_INSTALL_RESULT).setPackage(ctx.getPackageName());
            PendingIntent piIntent = PendingIntent.getBroadcast(
                    ctx, sid, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            session.commit(piIntent.getIntentSender());
        }
    }

    private static boolean obbSafeToClean(String stagedSlug, String curSlug) {
        return stagedSlug.isEmpty() || !stagedSlug.equals(curSlug);
    }

    private void onCancel(String slug, String title, String icon) {
        emit("cancelled", slug, title, icon, 0, "Отменено", "Загрузка остановлена", "");
    }

    private void emit(String status, String slug, String title, String icon, int pct, String speed, String step, String pkg) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("status", status);
            obj.put("slug", slug);
            obj.put("title", title);
            obj.put("icon", icon);
            obj.put("pct", pct);
            obj.put("speed", speed);
            obj.put("step", step);
            obj.put("pkg", pkg);
            listener.onStateChanged(obj);
        } catch (Exception ignored) {}
    }

    private static String inferFilename(String url, String slug) {
        String clean = url;
        int q = clean.indexOf('?');
        if (q > 0) clean = clean.substring(0, q);
        int slash = clean.lastIndexOf('/');
        String base = slash >= 0 ? clean.substring(slash + 1) : (slug + ".apk");
        if (!base.toLowerCase().endsWith(".apk") && !base.toLowerCase().endsWith(".xapk") && !base.toLowerCase().endsWith(".zip")) {
            base += ".apk";
        }
        return base.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static boolean looksLikeXapkOrSplitBundle(File f) {
        String name = f.getName().toLowerCase();
        if (name.endsWith(".xapk") || name.endsWith(".apks") || name.endsWith(".zip")) return true;
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            ZipEntry ze;
            int inspected = 0;
            while ((ze = zis.getNextEntry()) != null && inspected < 40) {
                inspected++;
                String n = ze.getName().toLowerCase();
                if (n.equals("manifest.json") || n.endsWith(".apk") || n.endsWith(".obb")) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    private static void cleanupDir(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] list = dir.listFiles();
        if (list != null) {
            for (File f : list) {
                if (f.isDirectory()) cleanupDir(f);
                else f.delete();
            }
        }
        dir.delete();
    }
}
