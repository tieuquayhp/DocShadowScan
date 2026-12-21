package com.example.docshadowscan;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Kho tài liệu của app: lưu, liệt kê, đổi tên, xuất file. */
final class FileStore {

    // ====== CẤU HÌNH ======
    static final String DIR_NAME = "documents";   // Thư mục tài liệu trong bộ nhớ riêng của app
    static final int JPEG_QUALITY = 95;           // Chất lượng JPEG khi lưu ảnh
    static final int PDF_PAGE_W = 595;            // Khổ A4 theo điểm (1/72 inch)
    static final int PDF_PAGE_H = 842;
    static final int PDF_MARGIN = 24;             // Lề trang PDF
    static final int MAX_NAME_LEN = 80;           // Độ dài tối đa của tên file (không tính đuôi)
    // ======================

    private FileStore() {
    }

    static File dir(Context c) {
        File base = c.getExternalFilesDir(null);
        if (base == null) base = c.getFilesDir();
        File d = new File(base, DIR_NAME);
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static boolean isPdf(File f) {
        return f.getName().toLowerCase(Locale.ROOT).endsWith(".pdf");
    }

    static String mimeOf(File f) {
        return isPdf(f) ? "application/pdf" : "image/jpeg";
    }

    static String extOf(File f) {
        String n = f.getName();
        int i = n.lastIndexOf('.');
        return i >= 0 ? n.substring(i) : "";
    }

    static String baseOf(File f) {
        String n = f.getName();
        int i = n.lastIndexOf('.');
        return i > 0 ? n.substring(0, i) : n;
    }

    /** Danh sách tài liệu, mới nhất trước. */
    static List<File> list(Context c) {
        List<File> out = new ArrayList<>();
        File[] files = dir(c).listFiles();
        if (files != null) {
            for (File f : files) {
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (f.isFile() && (n.endsWith(".pdf") || n.endsWith(".jpg"))) out.add(f);
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return out;
    }

    /** Làm sạch tên người dùng nhập: bỏ ký tự cấm, bỏ đuôi .pdf/.jpg gõ thừa, giới hạn độ dài. */
    static String sanitize(String raw, String fallback) {
        String s = raw == null ? "" : raw.trim();
        s = s.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_");
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".pdf") || lower.endsWith(".jpg")) s = s.substring(0, s.length() - 4);
        s = s.replaceAll("^\\.+", "").trim();
        if (s.length() > MAX_NAME_LEN) s = s.substring(0, MAX_NAME_LEN).trim();
        return s.isEmpty() ? fallback : s;
    }

    /** Tên chưa bị trùng: "abc.pdf" -> "abc (1).pdf" nếu đã tồn tại. */
    static File uniqueFile(File dir, String base, String ext) {
        File f = new File(dir, base + ext);
        int i = 1;
        while (f.exists()) {
            f = new File(dir, base + " (" + i + ")" + ext);
            i++;
        }
        return f;
    }

    static File saveJpeg(Context c, Bitmap bmp, String base) throws Exception {
        File f = uniqueFile(dir(c), base, ".jpg");
        try (OutputStream os = new FileOutputStream(f)) {
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, os)) {
                throw new IllegalStateException("compress");
            }
        }
        return f;
    }

    static File savePdf(Context c, Bitmap bmp, String base) throws Exception {
        File f = uniqueFile(dir(c), base, ".pdf");
        try (OutputStream os = new FileOutputStream(f)) {
            writePdf(bmp, os);
        }
        return f;
    }

    /** Sao chép một PDF (Uri do máy quét trả về) vào kho tài liệu với tên đã chọn. */
    static File importPdf(Context c, Uri src, String base) throws Exception {
        File f = uniqueFile(dir(c), base, ".pdf");
        try (InputStream in = c.getContentResolver().openInputStream(src);
             OutputStream out = new FileOutputStream(f)) {
            if (in == null) throw new IllegalStateException("no stream");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        return f;
    }

    /** Đổi tên; trả về file mới, hoặc null nếu tên đã tồn tại / đổi thất bại. */
    static File rename(File f, String newBase) {
        File target = new File(f.getParentFile(), newBase + extOf(f));
        if (target.getName().equals(f.getName())) return f;
        if (target.exists()) return null;
        return f.renameTo(target) ? target : null;
    }

    /** Sao chép file ra một Uri do người dùng chọn (Storage Access Framework). */
    static void copyTo(ContentResolver cr, File src, Uri dst) throws Exception {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = cr.openOutputStream(dst)) {
            if (out == null) throw new IllegalStateException("no stream");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    /** Ghi ảnh thành PDF 1 trang A4 (ảnh co vừa trang, giữ tỉ lệ, căn giữa). */
    static void writePdf(Bitmap bmp, OutputStream os) throws Exception {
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
}
