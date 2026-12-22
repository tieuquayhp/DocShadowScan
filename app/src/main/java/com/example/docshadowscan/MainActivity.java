package com.example.docshadowscan;

import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.IntentSenderRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.google.mlkit.vision.documentscanner.GmsDocumentScanner;
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions;
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning;
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult;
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
    private static final String NAME_PREFIX = "scan_"; // Tiền tố tên mặc định khi lưu
    private static final int SCAN_PAGE_LIMIT = 30;     // Số trang tối đa mỗi lần quét
    // ======================

    private ImageView preview;
    private View previewCard;
    private View emptyState;
    private ChipGroup chipGroup;
    private ProgressBar progress;

    private Bitmap original;   // Ảnh gốc sau khi nạp
    private Bitmap current;    // Ảnh đang hiển thị (đã qua bộ lọc)
    private Uri cameraUri;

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

    // Kết quả từ máy quét tài liệu của Google (ML Kit)
    private final ActivityResultLauncher<IntentSenderRequest> scanLauncher =
            registerForActivityResult(new ActivityResultContracts.StartIntentSenderForResult(), r -> {
                if (r.getResultCode() != RESULT_OK || r.getData() == null) return;
                GmsDocumentScanningResult res = GmsDocumentScanningResult.fromActivityResultIntent(r.getData());
                if (res == null || res.getPdf() == null) {
                    Toast.makeText(this, R.string.msg_save_fail, Toast.LENGTH_SHORT).show();
                    return;
                }
                final Uri pdfUri = res.getPdf().getUri();
                final int pages = res.getPdf().getPageCount();
                // Hỏi tên rồi lưu PDF nhiều trang vào kho tài liệu
                askName(R.string.dlg_name_pdf, defaultName(), base -> importScannedPdf(pdfUri, pages, base));
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        preview = findViewById(R.id.preview);
        previewCard = findViewById(R.id.previewCard);
        emptyState = findViewById(R.id.emptyState);
        progress = findViewById(R.id.progress);
        chipGroup = findViewById(R.id.chipGroup);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.action_camera) startScan();
            else if (id == R.id.action_pick) openPicker();
            else if (id == R.id.action_docs) openDocuments();
            else if (id == R.id.action_update) UpdateManager.check(this, true);
            else return false;
            return true;
        });

        // Tự kiểm tra bản mới khi mở app (tối đa 12 giờ/lần)
        UpdateManager.check(this, false);

        findViewById(R.id.btnCameraBig).setOnClickListener(v -> startScan());
        findViewById(R.id.btnPickBig).setOnClickListener(v -> openPicker());
        findViewById(R.id.btnSave).setOnClickListener(v -> saveCurrent(false));
        findViewById(R.id.btnSavePdf).setOnClickListener(v -> saveCurrent(true));
        findViewById(R.id.btnSharePdf).setOnClickListener(v -> sharePdf());

        // Chip bộ lọc: luôn áp dụng lên ảnh gốc
        findViewById(R.id.chipOriginal).setOnClickListener(v -> {
            if (needImage()) show(original);
        });
        findViewById(R.id.chipShadow).setOnClickListener(v -> {
            if (needImage()) applyShadowRemoval();
        });
        findViewById(R.id.chipBw).setOnClickListener(v -> {
            if (needImage()) applyLocal(Filter.BW);
        });
        findViewById(R.id.chipGray).setOnClickListener(v -> {
            if (needImage()) applyLocal(Filter.GRAY);
        });
        findViewById(R.id.chipLight).setOnClickListener(v -> {
            if (needImage()) applyLocal(Filter.LIGHT);
        });

        updateUi();
    }

    private void openDocuments() {
        startActivity(new Intent(this, DocumentsActivity.class));
    }

    // Chưa có ảnh thì báo và đưa chip về "Gốc"
    private boolean needImage() {
        if (original != null) return true;
        toastNoImage();
        chipGroup.check(R.id.chipOriginal);
        return false;
    }

    // Bật/tắt màn hình trống, khung ảnh, nút lưu và chip theo việc đã có ảnh hay chưa
    private void updateUi() {
        boolean has = current != null;
        previewCard.setVisibility(has ? View.VISIBLE : View.INVISIBLE);
        emptyState.setVisibility(has ? View.GONE : View.VISIBLE);
        for (int id : new int[]{R.id.btnSavePdf, R.id.btnSharePdf, R.id.btnSave}) {
            findViewById(id).setEnabled(has);
        }
        for (int i = 0; i < chipGroup.getChildCount(); i++) {
            chipGroup.getChildAt(i).setEnabled(has);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    // ---------- Nhập ảnh ----------

    // Mở máy quét của Google: tự nhận diện cạnh giấy, quét nhiều trang, cắt/xoay/lọc, xuất PDF
    private void startScan() {
        GmsDocumentScannerOptions options = new GmsDocumentScannerOptions.Builder()
                .setGalleryImportAllowed(true)
                .setPageLimit(SCAN_PAGE_LIMIT)
                .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
                .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                .build();
        GmsDocumentScanner scanner = GmsDocumentScanning.getClient(options);
        scanner.getStartScanIntent(this)
                .addOnSuccessListener(sender ->
                        scanLauncher.launch(new IntentSenderRequest.Builder(sender).build()))
                .addOnFailureListener(e -> {
                    // Thiếu Google Play services hoặc máy yếu: dùng camera thường
                    Toast.makeText(this, R.string.msg_scan_unavailable, Toast.LENGTH_LONG).show();
                    openCamera();
                });
    }

    private void importScannedPdf(Uri pdfUri, int pages, String base) {
        setBusy(true);
        executor.execute(() -> {
            File saved = null;
            try {
                saved = FileStore.importPdf(this, pdfUri, base);
            } catch (Exception ignored) {
            }
            final File result = saved;
            runOnUiThread(() -> {
                setBusy(false);
                if (result == null) {
                    Toast.makeText(this, R.string.msg_save_fail, Toast.LENGTH_SHORT).show();
                    return;
                }
                Snackbar.make(findViewById(R.id.root),
                                getString(R.string.msg_saved_pdf, pages, result.getName()), Snackbar.LENGTH_LONG)
                        .setAction(R.string.btn_docs, v -> openDocuments())
                        .show();
            });
        });
    }

    private interface NameCallback {
        void onName(String base);
    }

    // Hộp thoại đặt tên file; tên được làm sạch trước khi trả về
    private void askName(int titleRes, String fallback, NameCallback cb) {
        View content = getLayoutInflater().inflate(R.layout.dialog_name, null);
        final EditText input = content.findViewById(R.id.nameInput);
        input.setText(fallback);
        input.selectAll();
        new MaterialAlertDialogBuilder(this)
                .setTitle(titleRes)
                .setView(content)
                .setNegativeButton(R.string.dlg_cancel, null)
                .setPositiveButton(R.string.dlg_save, (d, w) ->
                        cb.onName(FileStore.sanitize(String.valueOf(input.getText()), fallback)))
                .show();
    }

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
                    chipGroup.check(R.id.chipOriginal);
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

    // ---------- Hiển thị ----------

    private void show(Bitmap bmp) {
        if (bmp == null) {
            toastNoImage();
            return;
        }
        current = bmp;
        preview.setImageBitmap(bmp);
        updateUi();
    }

    private void setBusy(boolean busy) {
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private void toastNoImage() {
        Toast.makeText(this, R.string.msg_no_image, Toast.LENGTH_SHORT).show();
    }

    // ---------- Lưu vào kho tài liệu ----------

    private String defaultName() {
        return NAME_PREFIX + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
    }

    /** Hỏi tên file rồi lưu ảnh đang hiển thị vào kho tài liệu (PDF hoặc JPG). */
    private void saveCurrent(boolean asPdf) {
        if (current == null) {
            toastNoImage();
            return;
        }
        final Bitmap bmp = current;
        final String fallback = defaultName();

        askName(asPdf ? R.string.dlg_name_pdf : R.string.dlg_name_img, fallback,
                base -> doSave(bmp, base, asPdf));
    }

    private void doSave(Bitmap bmp, String base, boolean asPdf) {
        setBusy(true);
        executor.execute(() -> {
            File saved = null;
            try {
                saved = asPdf ? FileStore.savePdf(this, bmp, base) : FileStore.saveJpeg(this, bmp, base);
            } catch (Exception ignored) {
            }
            final File result = saved;
            runOnUiThread(() -> {
                setBusy(false);
                if (result != null) {
                    // Thông báo đã lưu kèm lối tắt sang danh sách tài liệu
                    Snackbar.make(findViewById(R.id.root),
                                    getString(R.string.msg_saved, result.getName()), Snackbar.LENGTH_LONG)
                            .setAction(R.string.btn_docs, v -> openDocuments())
                            .show();
                } else {
                    Toast.makeText(this, R.string.msg_save_fail, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    // ---------- Chia sẻ PDF (không lưu vào kho) ----------

    private void sharePdf() {
        if (current == null) {
            toastNoImage();
            return;
        }
        final Bitmap bmp = current;
        final String name = defaultName() + ".pdf";
        setBusy(true);
        executor.execute(() -> {
            Uri uri = null;
            try {
                // Ghi PDF tạm vào cache rồi chia sẻ qua FileProvider
                File dir = new File(getCacheDir(), "pdf");
                if (dir.exists() || dir.mkdirs()) {
                    File f = new File(dir, name);
                    try (OutputStream os = new FileOutputStream(f)) {
                        FileStore.writePdf(bmp, os);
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
}
