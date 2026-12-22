package com.example.docshadowscan;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;
import androidx.core.content.pm.PackageInfoCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Kiểm tra bản mới trên GitHub Releases, tải APK và mở trình cài đặt. */
final class UpdateManager {
    // Repo chứa bản phát hành (public)
    private static final String REPO = "tieuquayhp/DocShadowScan";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final long AUTO_CHECK_INTERVAL_MS = 12L * 60 * 60 * 1000; // Tự kiểm tra tối đa 12 giờ/lần
    private static final String PREFS = "update";
    private static final String KEY_LAST_CHECK = "last_check";

    private UpdateManager() {}

    private static final class Release {
        long code;       // Số build (từ tag "vNN")
        String name;
        String notes;
        String apkUrl;
        long size;
    }

    /** manual = true: người dùng bấm kiểm tra, luôn báo kết quả. false: chạy ngầm khi mở app. */
    static void check(final Activity act, final boolean manual) {
        final SharedPreferences sp = act.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!manual && System.currentTimeMillis() - sp.getLong(KEY_LAST_CHECK, 0) < AUTO_CHECK_INTERVAL_MS) return;

        if (manual) Toast.makeText(act, R.string.upd_checking, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            Release r = null;
            boolean ok = true;
            try {
                r = fetchLatest();
                sp.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply();
            } catch (Exception e) {
                ok = false;
            }
            final Release rel = r;
            final boolean fetched = ok;
            act.runOnUiThread(() -> {
                if (act.isFinishing() || act.isDestroyed()) return;
                if (!fetched) {
                    if (manual) Toast.makeText(act, R.string.upd_error, Toast.LENGTH_LONG).show();
                } else if (rel != null && rel.code > currentCode(act)) {
                    showOffer(act, rel);
                } else if (manual) {
                    Toast.makeText(act, R.string.upd_latest, Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    private static long currentCode(Context c) {
        try {
            return PackageInfoCompat.getLongVersionCode(
                    c.getPackageManager().getPackageInfo(c.getPackageName(), 0));
        } catch (Exception e) {
            return Long.MAX_VALUE; // Không đọc được phiên bản thì không đề nghị cập nhật
        }
    }

    private static Release fetchLatest() throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(API).openConnection();
        con.setConnectTimeout(10000);
        con.setReadTimeout(15000);
        con.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            if (con.getResponseCode() != 200) throw new IllegalStateException("HTTP " + con.getResponseCode());
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(con.getInputStream(), "UTF-8"))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
            }
            JSONObject j = new JSONObject(sb.toString());
            Release r = new Release();
            // Tag có dạng v12 -> số build 12
            r.code = Long.parseLong(j.getString("tag_name").replaceAll("[^0-9]", ""));
            r.name = j.optString("name", j.getString("tag_name"));
            r.notes = j.optString("body", "").trim();
            JSONArray assets = j.getJSONArray("assets");
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                if (a.getString("name").toLowerCase().endsWith(".apk")) {
                    r.apkUrl = a.getString("browser_download_url");
                    r.size = a.optLong("size", 0);
                    break;
                }
            }
            return r.apkUrl == null ? null : r;
        } finally {
            con.disconnect();
        }
    }

    private static void showOffer(final Activity act, final Release r) {
        String msg = act.getString(R.string.upd_available_msg, r.name);
        if (!r.notes.isEmpty()) msg += "\n\n" + r.notes;
        new MaterialAlertDialogBuilder(act)
                .setTitle(R.string.upd_available)
                .setMessage(msg)
                .setNegativeButton(R.string.upd_later, null)
                .setPositiveButton(R.string.upd_now, (d, w) -> download(act, r))
                .show();
    }

    private static void download(final Activity act, final Release r) {
        // Cần quyền "cài ứng dụng không rõ nguồn" cho chính app này trước khi tải
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            new MaterialAlertDialogBuilder(act)
                    .setTitle(R.string.upd_perm_title)
                    .setMessage(R.string.upd_perm_msg)
                    .setNegativeButton(R.string.dlg_cancel, null)
                    .setPositiveButton(R.string.upd_open_settings, (d, w) -> act.startActivity(
                            new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + act.getPackageName()))))
                    .show();
            return;
        }

        View content = act.getLayoutInflater().inflate(R.layout.dialog_progress, null);
        final ProgressBar bar = content.findViewById(R.id.updBar);
        final TextView txt = content.findViewById(R.id.updText);
        final boolean[] cancelled = {false};
        final AlertDialog dlg = new MaterialAlertDialogBuilder(act)
                .setTitle(R.string.upd_downloading)
                .setView(content)
                .setCancelable(false)
                .setNegativeButton(R.string.dlg_cancel, (d, w) -> cancelled[0] = true)
                .show();

        new Thread(() -> {
            File dir = new File(act.getCacheDir(), "updates");
            File out = new File(dir, "BDCC-Scan.apk");
            String error = null;
            try {
                dir.mkdirs();
                downloadTo(r, out, cancelled, (done, total) -> act.runOnUiThread(() -> {
                    if (total > 0) {
                        bar.setIndeterminate(false);
                        bar.setProgress((int) (done * 100 / total));
                        txt.setText(android.text.format.Formatter.formatShortFileSize(act, done)
                                + " / " + android.text.format.Formatter.formatShortFileSize(act, total));
                    }
                }));
            } catch (Exception e) {
                error = e.getMessage() == null ? "error" : e.getMessage();
            }
            final String err = error;
            final boolean stop = cancelled[0];
            act.runOnUiThread(() -> {
                dlg.dismiss();
                if (stop) {
                    out.delete();
                } else if (err != null) {
                    out.delete();
                    Toast.makeText(act, R.string.upd_error, Toast.LENGTH_LONG).show();
                } else {
                    install(act, out);
                }
            });
        }).start();
    }

    private interface Progress {
        void on(long done, long total);
    }

    private static void downloadTo(Release r, File out, boolean[] cancelled, Progress p) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(r.apkUrl).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(30000);
        try {
            if (con.getResponseCode() != 200) throw new IllegalStateException("HTTP " + con.getResponseCode());
            long total = con.getContentLengthLong() > 0 ? con.getContentLengthLong() : r.size;
            try (InputStream in = con.getInputStream(); OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[32 * 1024];
                long done = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelled[0]) return;
                    os.write(buf, 0, n);
                    done += n;
                    p.on(done, total);
                }
            }
            if (total > 0 && out.length() != total) throw new IllegalStateException("size mismatch");
        } finally {
            con.disconnect();
        }
    }

    private static void install(Activity act, File apk) {
        Uri uri = FileProvider.getUriForFile(act, act.getPackageName() + ".fileprovider", apk);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            act.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(act, R.string.upd_error, Toast.LENGTH_LONG).show();
        }
    }
}
