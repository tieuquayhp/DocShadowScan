package com.example.docshadowscan;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.pdf.PdfDocument;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.View;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.namangarg.androiddocumentscannerandfilter.DocumentFilter;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    // ====== CẤU HÌNH ======
    private static final int MAX_SIDE = 2048;          // Cạnh dài tối đa khi nạp ảnh (tránh tràn bộ nhớ)
    private static final int JPEG_QUALITY = 95;        // Chất lượng JPEG khi lưu
    private static final String SAVE_FOLDER = "DocShadowScan"; // Thư mục con trong Pictures/ và Download/
    private static final int PDF_PAGE_W = 595;         // Khổ A4 theo điểm (1/72 inch)
    private static final int PDF_PAGE_H = 842;
    private static final int PDF_MARGIN = 24;          // Lề trang PDF
    // ======================

    private ImageView preview;
    private TextView hint;
    private ProgressBar progress;

    private Bitmap original;   // Ảnh gốc sau khi nạp
    private Bitmap current;    // Ảnh đang hiển thị (đã qua bộ lọc)
    private Uri cameraUri;
    private Runnable pendingAfterPermission; // Việc chờ chạy sau khi được cấp quyền ghi (Android 9 trở xuống)

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private final ActivityResultLauncher<Intent> pickLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
                if (r.getResultCode() == RESULT_OK && r.getData() != null && r.getData().getData() != null) {
                    loadImage(r.getData().getData());
                }
            });

    private final ActivityResultLauncher<Uri> cameraLauncher =
            registerForActivityResult(new ActivityResultContracts.TakePicture(), ok -> {
                if (ok && cameraUri != null) loadImage(cameraUri);
            });

    private final ActivityResultLauncher<String> storagePermLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted && pendingAfterPermission != null) pendingAfterPermission.run();
                else Toast.makeText(this, R.string.msg_save_fail, Toast.LENGTH_SHORT).show();
                pendingAfterPermission = null;
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        preview = findViewById(R.id.preview);
        hint = findViewById(R.id.hint);
        progress = findViewById(R.id.progress);

        findViewById(R.id.btnCamera).setOnClickListener(v -> openCamera());
        findViewById(R.id.btnPick).setOnClickListener(v -> openPicker());
        findViewById(R.id.btnSave).setOnClickListener(v -> saveCurrent());
        findViewById(R.id.btnSavePdf).setOnClickListener(v -> savePdf());
        findViewById(R.id.btnSharePdf).setOnClickListener(v -> sharePdf());

        findViewById(R.id.btnOriginal).setOnClickListener(v -> show(original));
        findViewById(R.id.btnShadow).setOnClickListener(v -> applyShadowRemoval());
        findViewById(R.id.btnBw).setOnClickListener(v -> applyLocal(Filter.BW));
        findViewById(R.id.btnGray).setOnClickListener(v -> applyLocal(Filter.GRAY));
        findViewById(R.id.btnLight).setOnClickListener(v -> applyLocal(Filter.LIGHT));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    // ---------- Nhập ảnh ----------

    private void openPicker() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*");
        pickLauncher.launch(i);
    }

    private void openCamera() {
        try {
            File dir = new File(getCacheDir(), "images");
            if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("mkdirs");
            File f = new File(dir, "capture_" + System.currentTimeMillis() + ".jpg");
            // Tạo URI FileProvider để app camera ghi ảnh vào
            cameraUri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
            cameraLauncher.launch(cameraUri);
        } catch (Exception e) {
            Toast.makeText(this, R.string.msg_load_fail, Toast.LENGTH_SHORT).show();
        }
    }

    private void loadImage(Uri uri) {
        setBusy(true);
        executor.execute(() -> {
            Bitmap bmp = null;
            try {
                bmp = decodeScaled(uri);
            } catch (Exception ignored) {
            }
            final Bitmap result = bmp;
            runOnUiThread(() -> {
                setBusy(false);
                if (result == null) {
                    Toast.makeText(this, R.string.msg_load_fail, Toast.LENGTH_SHORT).show();
                } else {
                    original = result;
                    show(original);
                }
            });
        });
    }

    private Bitmap decodeScaled(Uri uri) throws Exception {
        ContentResolver cr = getContentResolver();
        // Bước 1: đọc kích thước
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = cr.openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }
        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2;

        // Bước 2: nạp ảnh đã giảm kích thước
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        Bitmap bmp;
        try (InputStream in = cr.openInputStream(uri)) {
            bmp = BitmapFactory.decodeStream(in, null, opts);
        }
        if (bmp == null) return null;

        // Bước 3: xoay theo EXIF
        int degrees = 0;
        try (InputStream in = cr.openInputStream(uri)) {
            int o = new ExifInterface(in).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (o == ExifInterface.ORIENTATION_ROTATE_90) degrees = 90;
            else if (o == ExifInterface.ORIENTATION_ROTATE_180) degrees = 180;
            else if (o == ExifInterface.ORIENTATION_ROTATE_270) degrees = 270;
        } catch (Exception ignored) {
        }
        if (degrees != 0) {
            Matrix m = new Matrix();
            m.postRotate(degrees);
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
        }
        return bmp;
    }

    // ---------- Bộ lọc ----------

    private enum Filter { BW, GRAY, LIGHT }

    private void applyShadowRemoval() {
        if (original == null) {
            toastNoImage();
            return;
        }
        setBusy(true);
        try {
            // Khử bóng bằng thư viện AndroidDocumentFilter (xử lý nền, trả kết quả qua callback)
            new DocumentFilter().getShadowRemoval(original, new DocumentFilter.CallBack<Bitmap>() {
                @Override
                public void onCompleted(Bitmap bitmap) {
                    runOnUiThread(() -> {
                        setBusy(false);
                        if (bitmap != null) show(bitmap);
                        else Toast.makeText(MainActivity.this, R.string.msg_filter_fail, Toast.LENGTH_SHORT).show();
                    });
                }
            });
        } catch (Exception e) {
            setBusy(false);
            Toast.makeText(this, R.string.msg_filter_fail, Toast.LENGTH_SHORT).show();
        }
    }

    private void applyLocal(Filter f) {
        if (original == null) {
            toastNoImage();
            return;
        }
        setBusy(true);
        executor.execute(() -> {
            Bitmap out = null;
            try {
                switch (f) {
                    case GRAY: out = grayscale(original); break;
                    case LIGHT: out = lighten(original); break;
                    case BW: out = blackWhite(original); break;
                }
            } catch (Throwable ignored) {
            }
            final Bitmap result = out;
            runOnUiThread(() -> {
                setBusy(false);
                if (result != null) show(result);
                else Toast.makeText(this, R.string.msg_filter_fail, Toast.LENGTH_SHORT).show();
            });
        });
    }

    private static Bitmap applyMatrix(Bitmap src, ColorMatrix cm) {
        Bitmap out = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setColorFilter(new ColorMatrixColorFilter(cm));
        new Canvas(out).drawBitmap(src, 0, 0, p);
        return out;
    }

    private static Bitmap grayscale(Bitmap src) {
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(0f);
        return applyMatrix(src, cm);
    }

    private static Bitmap lighten(Bitmap src) {
        // Nhân sáng 1.15 và cộng 20 đơn vị cho mỗi kênh
        float s = 1.15f, o = 20f;
        ColorMatrix cm = new ColorMatrix(new float[]{
                s, 0, 0, 0, o,
                0, s, 0, 0, o,
                0, 0, s, 0, o,
                0, 0, 0, 1, 0});
        return applyMatrix(src, cm);
    }

    private static Bitmap blackWhite(Bitmap src) {
        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);

        // Tính ngưỡng Otsu trên ảnh xám
        int[] hist = new int[256];
        int[] gray = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int g = (int) (0.299f * ((c >> 16) & 0xFF) + 0.587f * ((c >> 8) & 0xFF) + 0.114f * (c & 0xFF));
            gray[i] = g;
            hist[g]++;
        }
        long total = px.length, sumAll = 0;
        for (int i = 0; i < 256; i++) sumAll += (long) i * hist[i];
        long sumB = 0, wB = 0;
        double best = -1;
        int threshold = 128;
        for (int t = 0; t < 256; t++) {
            wB += hist[t];
            if (wB == 0) continue;
            long wF = total - wB;
            if (wF == 0) break;
            sumB += (long) t * hist[t];
            double mB = (double) sumB / wB;
            double mF = (double) (sumAll - sumB) / wF;
            double between = (double) wB * wF * (mB - mF) * (mB - mF);
            if (between > best) {
                best = between;
                threshold = t;
            }
        }

        // Nhị phân hóa theo ngưỡng
        for (int i = 0; i < px.length; i++) {
            px[i] = gray[i] > threshold ? 0xFFFFFFFF : 0xFF000000;
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, w, 0, 0, w, h);
        return out;
    }

    // ---------- Hiển thị / lưu ----------

    private void show(Bitmap bmp) {
        if (bmp == null) {
            toastNoImage();
            return;
        }
        current = bmp;
        preview.setImageBitmap(bmp);
        hint.setVisibility(View.GONE);
    }

    private void setBusy(boolean busy) {
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private void toastNoImage() {
        Toast.makeText(this, R.string.msg_no_image, Toast.LENGTH_SHORT).show();
    }

    private void saveCurrent() {
        if (current == null) {
            toastNoImage();
            return;
        }
        // Android 9 trở xuống cần quyền ghi bộ nhớ
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            final Bitmap bmp = current;
            pendingAfterPermission = () -> doSave(bmp);
            storagePermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            return;
        }
        doSave(current);
    }

    // ---------- PDF ----------

    // Ghi ảnh hiện tại thành PDF 1 trang A4 (ảnh co vừa trang, giữ tỉ lệ, căn giữa)
    private void writePdf(Bitmap bmp, OutputStream os) throws Exception {
        PdfDocument doc = new PdfDocument();
        try {
            PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(PDF_PAGE_W, PDF_PAGE_H, 1).create();
            PdfDocument.Page page = doc.startPage(info);
            Canvas canvas = page.getCanvas();
            canvas.drawColor(0xFFFFFFFF);

            float availW = PDF_PAGE_W - 2f * PDF_MARGIN;
            float availH = PDF_PAGE_H - 2f * PDF_MARGIN;
            float scale = Math.min(availW / bmp.getWidth(), availH / bmp.getHeight());
            float w = bmp.getWidth() * scale, h = bmp.getHeight() * scale;
            float left = (PDF_PAGE_W - w) / 2f, top = (PDF_PAGE_H - h) / 2f;
            canvas.drawBitmap(bmp, null, new RectF(left, top, left + w, top + h),
                    new Paint(Paint.FILTER_BITMAP_FLAG));

            doc.finishPage(page);
            doc.writeTo(os);
        } finally {
            doc.close();
        }
    }

    private String newPdfName() {
        return "scan_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".pdf";
    }

    private void savePdf() {
        if (current == null) {
            toastNoImage();
            return;
        }
        // Android 9 trở xuống cần quyền ghi bộ nhớ để ghi vào thư mục Download
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            final Bitmap bmp = current;
            pendingAfterPermission = () -> doSavePdf(bmp);
            storagePermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            return;
        }
        doSavePdf(current);
    }

    @SuppressWarnings("deprecation")
    private void doSavePdf(Bitmap bmp) {
        setBusy(true);
        executor.execute(() -> {
            boolean ok = false;
            try {
                String name = newPdfName();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    // Ghi PDF vào Download/DocShadowScan qua MediaStore
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    v.put(MediaStore.Downloads.MIME_TYPE, "application/pdf");
                    v.put(MediaStore.Downloads.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS + "/" + SAVE_FOLDER);
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (uri != null) {
                        try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                            writePdf(bmp, os);
                            ok = true;
                        }
                    }
                } else {
                    // Android 9 trở xuống: ghi thẳng file vào thư mục Download
                    File dir = new File(Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS), SAVE_FOLDER);
                    if (dir.exists() || dir.mkdirs()) {
                        try (OutputStream os = new FileOutputStream(new File(dir, name))) {
                            writePdf(bmp, os);
                            ok = true;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            final boolean saved = ok;
            runOnUiThread(() -> {
                setBusy(false);
                Toast.makeText(this, saved ? R.string.msg_pdf_saved : R.string.msg_pdf_fail,
                        Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void sharePdf() {
        if (current == null) {
            toastNoImage();
            return;
        }
        final Bitmap bmp = current;
        setBusy(true);
        executor.execute(() -> {
            Uri uri = null;
            try {
                // Ghi PDF tạm vào cache rồi chia sẻ qua FileProvider
                File dir = new File(getCacheDir(), "pdf");
                if (dir.exists() || dir.mkdirs()) {
                    File f = new File(dir, newPdfName());
                    try (OutputStream os = new FileOutputStream(f)) {
                        writePdf(bmp, os);
                    }
                    uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
                }
            } catch (Exception ignored) {
            }
            final Uri shareUri = uri;
            runOnUiThread(() -> {
                setBusy(false);
                if (shareUri == null) {
                    Toast.makeText(this, R.string.msg_pdf_fail, Toast.LENGTH_SHORT).show();
                    return;
                }
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("application/pdf");
                send.putExtra(Intent.EXTRA_STREAM, shareUri);
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(send, getString(R.string.share_title)));
            });
        });
    }

    private void doSave(Bitmap bmp) {
        setBusy(true);
        executor.execute(() -> {
            boolean ok = false;
            try {
                String name = "scan_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".jpg";
                ContentValues v = new ContentValues();
                v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    v.put(MediaStore.Images.Media.RELATIVE_PATH,
                            Environment.DIRECTORY_PICTURES + "/" + SAVE_FOLDER);
                }
                // Ghi ảnh vào thư viện ảnh qua MediaStore
                Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                if (uri != null) {
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        ok = bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, os);
                    }
                }
            } catch (Exception ignored) {
            }
            final boolean saved = ok;
            runOnUiThread(() -> {
                setBusy(false);
                Toast.makeText(this, saved ? R.string.msg_saved : R.string.msg_save_fail,
                        Toast.LENGTH_SHORT).show();
            });
        });
    }
}
