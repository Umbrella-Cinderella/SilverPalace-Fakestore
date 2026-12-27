package com.sp.launcher;

import android.content.Context;
import android.net.Uri;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Root-backed deployment/restoration of the local Play authorization service. */
final class Deployer {
    static final String GAME_PKG = "com.elementagames.silverpalace.google";
    static final String VENDING = "com.android.vending";
    static final String FAKE_MAIN = VENDING + "/.MainActivity";
    static final String WORK = "/data/local/tmp/sp_launcher";
    static final String WORK_SHELL = "/data/local/tmp/sp_launcher_shell";
    static final String SHELL_PAYLOAD = "/data/local/tmp/sp_launcher_payload.json";
    static final String BACKUP = "/data/local/tmp/sp_launcher_backup";
    static final String BACKUP_SHELL = "/data/local/tmp/sp_launcher_backup_shell";
    static final String LEGACY_PLAY = "/data/local/tmp/playbk";
    static final String LEGACY_DATA = "/data/local/tmp/playdata.tar";
    static final long FAKE_VERSION = 999999999L;

    private Deployer() {}

    static String work() { return RootShell.isRoot() ? WORK : WORK_SHELL; }
    static String payloadPath() { return RootShell.isRoot() ? WORK + "/payload.json" : SHELL_PAYLOAD; }
    static boolean hasDataBackup() {
        return RootShell.isRoot() && RootShell.exec("test -f " + BACKUP + "/play_data.tar").ok;
    }

    static String status() {
        StringBuilder sb = new StringBuilder();
        sb.append("执行模式: ").append(RootShell.modeLabel()).append('\n');
        String v = versionCode(VENDING);
        if (v == null) {
            sb.append("Play 服务: 未安装\n");
        } else if (FAKE_VERSION == parseLong(v, -1)) {
            sb.append("Play 服务: 本地假 Play (").append(v).append(")\n");
        } else {
            sb.append("Play 服务: 官方 Play (").append(v).append(")\n");
        }
        String g = versionCode(GAME_PKG);
        sb.append("白银之城: ").append(g == null ? "未安装" : "已安装 versionCode=" + g).append('\n');
        String bk = backupDir();
        sb.append("官方 Play 备份: ").append(bk == null ? "未找到" : bk).append('\n');
        sb.append("Play 账号数据备份: ").append(hasDataBackup() ? "有" : "无").append('\n');
        String p = RootShell.exec("cat " + payloadPath() + " 2>/dev/null | head -c 4096").out;
        String pv = extractVer(p);
        sb.append("当前生效 payload: ").append(pv == null ? "内置默认" : "ver " + pv);
        return sb.toString();
    }

    static void deploy(Context ctx, String payloadJson, List<Uri> apkUris, RootShell.Logger log) throws Exception {
        if (!RootShell.available()) throw new Exception("未获得 Root 或 Shizuku 权限，无法替换 com.android.vending");
        File inbox = new File(ctx.getFilesDir(), "incoming");
        deleteRec(inbox);
        inbox.mkdirs();

        // 1) 写入运行时 payload（假 Play 启动时读取，无需重新编译假 Play APK）
        File payloadFile = new File(inbox, "payload.json");
        writeUtf8(payloadFile, payloadJson);
        step(log, "1/6 写入 payload.json");
        require(RootShell.copyToRoot(payloadFile, payloadPath(), log), "写入 payload 失败");

        // 2) 备份官方 Play APK（root 额外备份账号数据；Shizuku 只能备份 APK）
        String bk = backupDir();
        String curV = versionCode(VENDING);
        if (bk == null && curV != null && parseLong(curV, 0) != FAKE_VERSION) {
            if (RootShell.isRoot()) {
                step(log, "2/6 备份官方 Play APK 与数据");
                require(RootShell.exec(
                        "D=$(ls -d /data/app/*/com.android.vending-* 2>/dev/null | head -n1); "
                                + "mkdir -p " + BACKUP + "/play; "
                                + "if [ -n \"$D\" ]; then cp -a \"$D\"/. " + BACKUP + "/play/; fi; "
                                + "tar -cf " + BACKUP + "/play_data.tar -C /data/user/0 com.android.vending 2>/dev/null || true; "
                                + "ls " + BACKUP + "/play/*.apk 2>/dev/null | wc -l", log), "备份官方 Play 失败");
            } else {
                step(log, "2/6 备份官方 Play APK（Shizuku 模式不含账号数据）");
                String dir = BACKUP_SHELL + "/play";
                StringBuilder cmd = new StringBuilder("mkdir -p '" + dir + "'; ");
                int idx = 0;
                for (String l : RootShell.exec("pm path " + VENDING).out.split("\n")) {
                    l = l.trim();
                    if (!l.startsWith("package:")) continue;
                    String fn = idx == 0 ? "base.apk" : ("split" + idx + ".apk");
                    cmd.append("cat '").append(l.substring(8)).append("' > '").append(dir)
                            .append("/").append(fn).append("'; ");
                    idx++;
                }
                if (idx == 0) throw new Exception("未找到官方 Play APK 路径");
                require(RootShell.exec(cmd.toString(), log), "备份官方 Play APK 失败");
            }
        } else {
            step(log, "2/6 跳过备份（已有备份或当前已是假 Play）");
        }

        // 3) 释放内置假 Play APK 模板
        File fakeApk = new File(inbox, "fake_play.apk");
        copyAsset(ctx, "fake_play.apk", fakeApk);
        step(log, "3/6 释放假 Play APK 模板 (" + (fakeApk.length() / 1024) + " KB)");
        require(RootShell.copyToRoot(fakeApk, work() + "/fake_play.apk", log), "释放假 Play APK 失败");

        // 4) 卸载当前 Play 并安装假 Play
        step(log, "4/6 替换 com.android.vending");
        RootShell.exec("am force-stop " + VENDING, log);
        RootShell.exec("pm uninstall " + VENDING, log);
        require(RootShell.exec("pm install -r " + work() + "/fake_play.apk", log), "安装假 Play 失败");

        // 5) 启动假 Play MainActivity（解除 stopped 状态，拉起两个粘性服务）
        step(log, "5/6 启动假 Play 服务");
        require(RootShell.exec("am start -n " + FAKE_MAIN, log), "启动假 Play Activity 失败");
        Thread.sleep(600);

        // 6) 安装用户选择的官方游戏 APK / 整包（可选）
        if (apkUris != null && !apkUris.isEmpty()) {
            File gameDir = new File(inbox, "game");
            gameDir.mkdirs();
            List<File> localApks = expandApks(ctx, apkUris, gameDir, log);
            if (localApks.isEmpty()) {
                throw new Exception("导入的文件里没有找到 .apk（支持 .apk / .apks / .xapk / .zip）");
            }
            step(log, "6/6 安装官方游戏 APK (" + localApks.size() + " 个)");
            List<String> remote = new ArrayList<>();
            for (File f : localApks) {
                String rp = work() + "/game/" + f.getName();
                require(RootShell.copyToRoot(f, rp, log), "复制 APK 失败: " + f.getName());
                remote.add(rp);
            }
            // -i com.android.vending 让安装来源为假 Play，与实测部署一致
            installSession(remote, VENDING, true, log);
            RootShell.exec("rm -rf " + work() + "/game", log);
        } else {
            step(log, "6/6 未选择 APK，保留已安装的游戏");
        }

        // 启动游戏
        step(log, "启动游戏");
        String comp = RootShell.exec("cmd package resolve-activity --brief " + GAME_PKG + " | tail -n 1").out;
        if (comp.startsWith(GAME_PKG + "/")) {
            RootShell.exec("am start -n '" + comp + "'", log);
        } else {
            RootShell.exec("monkey -p " + GAME_PKG + " -c android.intent.category.LAUNCHER 1", log);
        }
        log.log("完成：已进入游戏，如提示缺少密钥请确认 payload 版本与游戏版本一致。");
        deleteRec(inbox);
    }

    static void restore(RootShell.Logger log) throws Exception {
        if (!RootShell.available()) throw new Exception("未获得 Root 或 Shizuku 权限");
        String bk = backupDir();
        if (bk == null) throw new Exception("找不到官方 Play 备份（" + BACKUP + "/play 或 " + LEGACY_PLAY + "）");
        String dataTar = BACKUP + "/play_data.tar";

        step(log, "1/4 卸载假 Play");
        RootShell.exec("am force-stop " + VENDING, log);
        RootShell.exec("pm uninstall " + VENDING, log);

        step(log, "2/4 安装官方 Play (" + bk + ")");
        List<String> apks = new ArrayList<>();
        for (String name : RootShell.exec("ls -1 " + bk + "/*.apk 2>/dev/null").out.split("\n")) {
            if (name.trim().endsWith(".apk")) apks.add(name.trim());
        }
        if (apks.isEmpty()) throw new Exception("备份目录中没有 APK: " + bk);
        installSession(apks, null, true, log);

        step(log, "3/4 还原官方 Play 账号数据");
        if (!RootShell.isRoot()) {
            log.log("  当前为 Shizuku(ADB) 模式，无权读写 /data/user/0/com.android.vending，跳过数据还原（Play 需重新登录）");
        } else if (RootShell.exec("test -f " + dataTar).ok
                || RootShell.exec("test -f " + LEGACY_DATA).ok) {
            String tar = RootShell.exec("test -f " + dataTar).ok ? dataTar : LEGACY_DATA;
            RootShell.exec("am force-stop " + VENDING, log);
            RootShell.exec("rm -rf /data/user/0/" + VENDING + " && tar xf " + tar + " -C /data/user/0 || true", log);
            String uid = RootShell.exec("dumpsys package " + VENDING + " | grep -m1 appId=").out;
            Matcher m = Pattern.compile("appId=(\\d+)").matcher(uid);
            if (m.find()) {
                RootShell.exec("chown -R " + m.group(1) + ":" + m.group(1) + " /data/user/0/" + VENDING, log);
            }
            RootShell.exec("restorecon -R /data/user/0/" + VENDING, log);
        } else {
            log.log("  未找到数据备份，跳过数据还原");
        }

        step(log, "4/4 完成");
        log.log("官方 Play 已还原，建议重启一次手机以清理服务状态。");
    }

    static void startFakeOnly(RootShell.Logger log) throws Exception {
        if (!RootShell.available()) throw new Exception("未获得 Root 或 Shizuku 权限");
        require(RootShell.exec("am start -n " + FAKE_MAIN, log), "启动假 Play 失败");
        log.log("假 Play 服务已启动。");
    }

    private static void installSession(List<String> paths, String installer, boolean replace,
                                       RootShell.Logger log) throws Exception {
        StringBuilder cmd = new StringBuilder("pm install-create");
        if (replace) cmd.append(" -r");
        if (installer != null) cmd.append(" -i ").append(installer);
        RootShell.Result cr = RootShell.exec(cmd.toString(), log);
        Matcher m = Pattern.compile("session \\[(\\d+)\\]").matcher(cr.out);
        if (!cr.ok || !m.find()) throw new Exception("创建安装会话失败: " + cr.out);
        String sid = m.group(1);
        for (int i = 0; i < paths.size(); i++) {
            RootShell.Result wr = RootShell.exec(
                    "pm install-write " + sid + " split" + i + " '" + paths.get(i) + "'", log);
            if (!wr.ok || !wr.out.contains("Success")) {
                RootShell.exec("pm install-abandon " + sid, log);
                throw new Exception("写入 split 失败: " + paths.get(i) + " -> " + wr.out);
            }
        }
        RootShell.Result cm = RootShell.exec("pm install-commit " + sid, log);
        if (!cm.ok || !cm.out.contains("Success")) throw new Exception("提交安装失败: " + cm.out);
    }

    private static String versionCode(String pkg) {
        String r = RootShell.exec("dumpsys package " + pkg + " | grep -m1 versionCode=").out;
        Matcher m = Pattern.compile("versionCode=(\\d+)").matcher(r);
        return m.find() ? m.group(1) : null;
    }

    private static long parseLong(String s, long def) {
        try { return Long.parseLong(s); } catch (Throwable t) { return def; }
    }

    private static String extractVer(String json) {
        try {
            return new JSONObject(json).optString("ver", null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String backupDir() {
        if (RootShell.isRoot() && RootShell.exec("test -d " + BACKUP + "/play").ok) return BACKUP + "/play";
        if (RootShell.exec("test -d " + BACKUP_SHELL + "/play").ok) return BACKUP_SHELL + "/play";
        if (RootShell.exec("test -d " + LEGACY_PLAY).ok) return LEGACY_PLAY;
        return null;
    }

    private static void require(RootShell.Result r, String msg) throws Exception {
        if (!r.ok) throw new Exception(msg + ": " + r.out);
    }

    private static void step(RootShell.Logger log, String s) {
        log.log("== " + s + " ==");
    }

    private static void copyAsset(Context ctx, String name, File dst) throws Exception {
        InputStream in = ctx.getAssets().open(name);
        try { copy(in, dst); } finally { in.close(); }
    }

    /** Accepts loose .apk files and .apks / .xapk / .zip bundles, returning extracted APK files. */
    private static List<File> expandApks(Context ctx, List<Uri> uris, File outDir,
                                         RootShell.Logger log) throws Exception {
        List<File> apks = new ArrayList<>();
        int idx = 0, bundleIdx = 0;
        for (Uri uri : uris) {
            String name = displayName(ctx, uri);
            String lower = name.toLowerCase();
            if (lower.endsWith(".apks") || lower.endsWith(".xapk") || lower.endsWith(".zip")) {
                log.log("解包整包: " + name);
                File bundle = new File(outDir, "bundle" + (bundleIdx++) + ".zip");
                copyUri(ctx, uri, bundle);
                ZipFile zf = new ZipFile(bundle);
                try {
                    Enumeration<? extends ZipEntry> en = zf.entries();
                    while (en.hasMoreElements()) {
                        ZipEntry ent = en.nextElement();
                        if (ent.isDirectory()) continue;
                        String entryName = ent.getName();
                        if (!entryName.toLowerCase().endsWith(".apk")) continue;
                        File dst = new File(outDir, String.format("split%03d.apk", idx++));
                        InputStream ein = zf.getInputStream(ent);
                        try { copyWithoutClosingInput(ein, dst); } finally { ein.close(); }
                        apks.add(dst);
                        log.log("  + " + entryName + " (" + (dst.length() / 1024) + " KB)");
                    }
                } finally {
                    zf.close();
                    bundle.delete();
                }
            } else {
                File dst = new File(outDir, String.format("split%03d.apk", idx++));
                copyUri(ctx, uri, dst);
                apks.add(dst);
                log.log("APK: " + name + " (" + (dst.length() / 1024) + " KB)");
            }
        }
        return apks;
    }

    private static String displayName(Context ctx, Uri uri) {
        try (android.database.Cursor c = ctx.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                if (i < 0) i = c.getColumnIndex("_display_name");
                if (i >= 0) return c.getString(i);
            }
        } catch (Throwable ignore) {
        }
        String seg = uri.getLastPathSegment();
        return seg == null ? "input" : seg;
    }

    static void copyUri(Context ctx, Uri uri, File dst) throws Exception {
        InputStream in = ctx.getContentResolver().openInputStream(uri);
        if (in == null) throw new Exception("无法读取文件: " + uri);
        try { copy(in, dst); } finally { in.close(); }
    }

    private static void copy(InputStream in, File dst) throws Exception {
        try {
            copyWithoutClosingInput(in, dst);
        } finally {
            in.close();
        }
    }

    private static void copyWithoutClosingInput(InputStream in, File dst) throws Exception {
        OutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            out.close();
        }
    }

    private static void writeUtf8(File f, String s) throws Exception {
        OutputStream out = new FileOutputStream(f);
        try { out.write(s.getBytes("UTF-8")); } finally { out.close(); }
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRec(k);
        f.delete();
    }
}
