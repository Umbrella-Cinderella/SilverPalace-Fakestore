package com.sp.launcher;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import rikka.shizuku.Shizuku;

public class MainActivity extends Activity {
    private static final int REQ_APK_FILES = 1001;
    private static final int REQ_APK_DIR = 1002;
    private static final int REQ_PAYLOAD = 1003;
    private static final int REQ_SHIZUKU = 2001;
    private static final int MODE_AUTO = 0, MODE_ROOT = 1, MODE_SHIZUKU = 2;

    private TextView tvStatus, tvApkList, tvPayloadStatus, tvLog;
    private Button btnMode;
    private EditText etKey, etJws;
    private LinearLayout manualBox;
    private String defaultPayload = "";
    private String activePayload = "";
    private String payloadLabel = "内置默认";
    private final List<Uri> apkUris = new ArrayList<>();
    private boolean running = false;
    private int mode = MODE_AUTO;

    private final Shizuku.OnRequestPermissionResultListener permListener = (code, grantResult) -> {
        boolean ok = grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED;
        log(ok ? "Shizuku 授权成功" : "Shizuku 授权被拒绝");
        selectRunnerAsync();
    };
    private final Shizuku.OnBinderReceivedListener binderListener = () -> selectRunnerAsync();
    private final Shizuku.OnBinderDeadListener binderDeadListener = () -> selectRunnerAsync();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        getWindow().setStatusBarColor(getResources().getColor(R.color.bg));

        tvStatus = findViewById(R.id.tvStatus);
        tvApkList = findViewById(R.id.tvApkList);
        tvPayloadStatus = findViewById(R.id.tvPayloadStatus);
        tvLog = findViewById(R.id.tvLog);
        etKey = findViewById(R.id.etKey);
        etJws = findViewById(R.id.etJws);
        manualBox = findViewById(R.id.manualBox);

        tvLog.setMovementMethod(android.text.method.ScrollingMovementMethod.getInstance());
        btnMode = findViewById(R.id.btnMode);
        Shizuku.addRequestPermissionResultListener(permListener);
        Shizuku.addBinderReceivedListenerSticky(binderListener);
        Shizuku.addBinderDeadListener(binderDeadListener);

        defaultPayload = readAsset("payload.default.json");
        activePayload = defaultPayload;
        updatePayloadLabel();
        log("就绪。首次使用请先点「生成并一键启动」。");
        selectRunnerAsync();

        findViewById(R.id.btnPickFiles).setOnClickListener(v -> pickApkFiles());
        findViewById(R.id.btnPickDir).setOnClickListener(v -> pickApkDir());
        findViewById(R.id.btnPickPayload).setOnClickListener(v -> pickPayload());
        findViewById(R.id.btnResetPayload).setOnClickListener(v -> {
            activePayload = defaultPayload;
            payloadLabel = "内置默认";
            updatePayloadLabel();
            log("已切换回内置默认 payload");
        });
        findViewById(R.id.btnManual).setOnClickListener(v -> {
            int vis = manualBox.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE;
            manualBox.setVisibility(vis);
        });
        findViewById(R.id.btnApplyManual).setOnClickListener(v -> applyManual());
        findViewById(R.id.btnDeploy).setOnClickListener(v -> runAsync(this::doDeploy));
        findViewById(R.id.btnRestore).setOnClickListener(v -> runAsync(this::doRestore));
        findViewById(R.id.btnStartFake).setOnClickListener(v -> runAsync(this::doStartFake));
        findViewById(R.id.btnClearLog).setOnClickListener(v -> tvLog.setText(""));
        findViewById(R.id.btnMode).setOnClickListener(v -> {
            mode = (mode + 1) % 3;
            updateModeLabel();
            selectRunnerAsync();
        });
        findViewById(R.id.btnShizuku).setOnClickListener(v -> requestShizuku());
    }

    @Override
    protected void onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permListener);
        Shizuku.removeBinderReceivedListener(binderListener);
        Shizuku.removeBinderDeadListener(binderDeadListener);
        super.onDestroy();
    }

    private void updateModeLabel() {
        String name = mode == MODE_AUTO ? "自动" : (mode == MODE_ROOT ? "仅 Root" : "仅 Shizuku");
        btnMode.setText("模式: " + name);
    }

    private void requestShizuku() {
        try {
            if (!Shizuku.pingBinder()) {
                log("Shizuku 服务未启动：请在 Shizuku 应用中用无线调试/连接电脑启动服务");
                return;
            }
            if (Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                log("Shizuku 已授权");
                selectRunnerAsync();
            } else {
                Shizuku.requestPermission(REQ_SHIZUKU);
            }
        } catch (Throwable t) {
            log("Shizuku 请求失败: " + t);
        }
    }

    private void selectRunnerAsync() {
        new Thread(() -> {
            RootShell.Runner chosen = null;
            if (mode != MODE_SHIZUKU) {
                try {
                    RootShell.SuRunner su = new RootShell.SuRunner();
                    if (su.exec("id", false, null).out.contains("uid=0")) chosen = su;
                } catch (Throwable ignore) {
                }
            }
            if (chosen == null && mode != MODE_ROOT && ShizukuRunner.ready()) {
                try {
                    chosen = new ShizukuRunner(this);
                } catch (Throwable t) {
                    log("Shizuku 绑定失败: " + t);
                }
            }
            RootShell.setRunner(chosen);
            runOnUiThread(() -> {
                updateModeLabel();
                log("执行通道: " + RootShell.modeLabel());
            });
            refreshStatus();
        }).start();
    }

    private void doDeploy() throws Exception {
        Deployer.deploy(this, activePayload, new ArrayList<>(apkUris), this::log);
        refreshStatus();
    }

    private void doRestore() throws Exception {
        Deployer.restore(this::log);
        refreshStatus();
    }

    private void doStartFake() throws Exception {
        Deployer.startFakeOnly(this::log);
        refreshStatus();
    }

    private void refreshStatus() {
        new Thread(() -> {
            final String s = Deployer.status();
            runOnUiThread(() -> tvStatus.setText(s));
        }).start();
    }

    private void runAsync(Task task) {
        if (running) {
            Toast.makeText(this, "上一项操作仍在进行中", Toast.LENGTH_SHORT).show();
            return;
        }
        running = true;
        new Thread(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                log("错误: " + t.getMessage());
            } finally {
                running = false;
            }
        }).start();
    }

    private interface Task { void run() throws Exception; }

    private void pickApkFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/vnd.android.package-archive", "*/*"});
        startActivityForResult(i, REQ_APK_FILES);
    }

    private void pickApkDir() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        startActivityForResult(i, REQ_APK_DIR);
    }

    private void pickPayload() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQ_PAYLOAD);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_APK_FILES) {
            apkUris.clear();
            ClipData cd = data.getClipData();
            if (cd != null) {
                for (int i = 0; i < cd.getItemCount(); i++) apkUris.add(cd.getItemAt(i).getUri());
            } else if (data.getData() != null) {
                apkUris.add(data.getData());
            }
            updateApkLabel();
        } else if (requestCode == REQ_APK_DIR) {
            runAsync(() -> {
                List<Uri> found = collectApksFromTree(data.getData());
                runOnUiThread(() -> {
                    apkUris.clear();
                    apkUris.addAll(found);
                    updateApkLabel();
                    log("目录中找到 " + found.size() + " 个 APK");
                });
            });
        } else if (requestCode == REQ_PAYLOAD) {
            runAsync(() -> {
                String name = displayName(data.getData());
                String text = readUri(data.getData());
                JSONObject j = new JSONObject(text);
                if (!j.has("key_b64") || !j.has("jws")) {
                    throw new Exception("payload.json 缺少 key_b64 或 jws 字段");
                }
                runOnUiThread(() -> {
                    activePayload = text;
                    payloadLabel = "导入: " + name + " (ver " + j.optString("ver", "?") + ")";
                    updatePayloadLabel();
                    log("已导入 payload: " + payloadLabel);
                });
            });
        }
    }

    private void applyManual() {
        String key = etKey.getText().toString().trim();
        String jws = etJws.getText().toString().trim();
        if (key.length() < 32 || jws.length() < 50) {
            Toast.makeText(this, "KEY_B64 或 JWS 看起来不完整", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            JSONObject j = new JSONObject();
            j.put("ver", "custom");
            j.put("key_b64", key);
            j.put("jws", jws);
            activePayload = j.toString();
            payloadLabel = "手动输入";
            updatePayloadLabel();
            log("已应用手动凭据");
        } catch (Exception e) {
            log("手动凭据解析失败: " + e.getMessage());
        }
    }

    private void updateApkLabel() {
        if (apkUris.isEmpty()) {
            tvApkList.setText("尚未选择（支持 .apk / .apks / .xapk / .zip 整包；留空则复用已装游戏）");
        } else {
            StringBuilder sb = new StringBuilder("已选 " + apkUris.size() + " 个 APK:\n");
            for (Uri u : apkUris) sb.append("  ").append(displayName(u)).append('\n');
            tvApkList.setText(sb.toString().trim());
        }
    }

    private void updatePayloadLabel() {
        tvPayloadStatus.setText("当前凭据: " + payloadLabel);
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                if (idx < 0) idx = c.getColumnIndex("_display_name");
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Throwable ignore) {
        }
        String p = uri.getLastPathSegment();
        return p == null ? uri.toString() : p;
    }

    private List<Uri> collectApksFromTree(Uri treeUri) throws Exception {
        List<Uri> out = new ArrayList<>();
        String rootId = DocumentsContract.getTreeDocumentId(treeUri);
        walkTree(treeUri, rootId, out, 0);
        return out;
    }

    private void walkTree(Uri treeUri, String docId, List<Uri> out, int depth) throws Exception {
        if (depth > 6) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
        try (Cursor c = getContentResolver().query(children,
                new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                String id = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    walkTree(treeUri, id, out, depth + 1);
                } else if (name != null && name.toLowerCase().endsWith(".apk")) {
                    out.add(DocumentsContract.buildDocumentUriUsingTree(treeUri, id));
                }
            }
        }
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            return new String(readAll(in), "UTF-8");
        } catch (Throwable t) {
            return "{}";
        }
    }

    private String readUri(Uri uri) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            return new String(readAll(in), "UTF-8");
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private void log(final String line) {
        runOnUiThread(() -> {
            String cur = tvLog.getText().toString();
            if (cur.length() > 20000) cur = cur.substring(cur.length() - 15000);
            tvLog.setText(cur + (cur.isEmpty() ? "" : "\n") + line);
            int n = tvLog.getLineCount();
            if (n > 0 && tvLog.getLayout() != null) {
                tvLog.scrollTo(0, Math.max(0, tvLog.getLayout().getLineTop(n) - tvLog.getHeight()));
            }
        });
    }
}
