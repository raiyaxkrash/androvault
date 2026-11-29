package com.digma.androvault;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class RootHelper {
    public static final class CmdResult {
        public final int code;
        public final String output;
        public CmdResult(int code, String output) {
            this.code = code;
            this.output = output;
        }
        public boolean ok() { return code == 0; }
    }

    private RootHelper() {}

    public static String q(String s) {
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    public static CmdResult run(String cmd, int timeoutSec) {
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(line);
                }
            }
            boolean done = p.waitFor(timeoutSec, TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                return new CmdResult(-1, "Command timed out after " + timeoutSec + "s");
            }
            return new CmdResult(p.exitValue(), sb.toString().trim());
        } catch (Exception e) {
            return new CmdResult(-1, e.getMessage() != null ? e.getMessage() : "su failed");
        } finally {
            if (p != null) p.destroy();
        }
    }

    public static boolean checkRoot() {
        CmdResult r = run("id", 5);
        return r.ok() && r.output.contains("uid=0");
    }

    public static CmdResult installSingleApk(File apkFile) {
        // -r: replace existing, -d: allow version downgrade
        CmdResult r = run("pm install -r -d " + q(apkFile.getAbsolutePath()), 120);
        if (!r.ok() || !r.output.contains("Success")) {
            return new CmdResult(r.code == 0 ? 1 : r.code, humanizePmError(r.output));
        }
        return r;
    }

    public static CmdResult installSplitApks(List<File> apkFiles) {
        if (apkFiles.isEmpty()) return new CmdResult(1, "В архиве не найдены APK-файлы");
        if (apkFiles.size() == 1) return installSingleApk(apkFiles.get(0));

        CmdResult create = run("pm install-create -r -d", 20);
        String sid = "";
        if (create.ok()) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\[(\\d+)\\]").matcher(create.output);
            if (m.find()) sid = m.group(1);
        }
        if (sid.isEmpty()) {
            return new CmdResult(1, "Не удалось создать сессию pm install-create: " + create.output);
        }

        for (int i = 0; i < apkFiles.size(); i++) {
            File f = apkFiles.get(i);
            String splitName = "split_" + i + ".apk";
            String cmd = "pm install-write -S " + f.length() + " " + sid + " " + splitName + " " + q(f.getAbsolutePath());
            CmdResult w = run(cmd, 90);
            if (!w.ok() || !w.output.contains("Success")) {
                run("pm install-abandon " + sid, 10);
                return new CmdResult(1, "Ошибка записи split APK (" + f.getName() + "): " + humanizePmError(w.output));
            }
        }

        CmdResult commit = run("pm install-commit " + sid, 90);
        if (!commit.ok() || !commit.output.contains("Success")) {
            run("pm install-abandon " + sid, 10);
            return new CmdResult(1, humanizePmError(commit.output));
        }
        return commit;
    }

    public static CmdResult copyObbDir(File srcObbDir, String pkgName) {
        if (srcObbDir == null || !srcObbDir.exists()) return new CmdResult(0, "no obb");
        String dest = "/sdcard/Android/obb/" + pkgName;
        String cmd = "mkdir -p " + q(dest) + " && cp -rf " + q(srcObbDir.getAbsolutePath()) + "/. " + q(dest) + "/ && chmod -R 0664 " + q(dest);
        return run(cmd, 90);
    }

    public static CmdResult uninstallPackage(String pkgName) {
        if (pkgName == null || pkgName.isEmpty()) return new CmdResult(1, "Неизвестный пакет");
        CmdResult r = run("pm uninstall " + q(pkgName), 45);
        if (!r.ok() || !r.output.contains("Success")) {
            return new CmdResult(r.code == 0 ? 1 : r.code, r.output);
        }
        return r;
    }

    private static String humanizePmError(String raw) {
        if (raw == null || raw.isEmpty()) return "Неизвестная ошибка установки";
        if (raw.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") || raw.contains("signatures do not match")) {
            return "SIGN_MISMATCH:Конфликт подписей (Оригинал ↔ Мод). Удалите старую версию и установите заново.";
        }
        if (raw.contains("INSTALL_FAILED_VERSION_DOWNGRADE")) {
            return "Установлена более новая версия.";
        }
        if (raw.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE")) {
            return "Недостаточно памяти на устройстве.";
        }
        if (raw.contains("INSTALL_FAILED_NO_MATCHING_ABIS")) {
            return "Несовместимая архитектура CPU (нужен arm64-v8a / universal).";
        }
        return raw;
    }
}
