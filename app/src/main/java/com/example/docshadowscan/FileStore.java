package com.example.docshadowscan;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.graphics.pdf.PdfRenderer;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.io.MemoryUsageSetting;
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject;

import java.io.ByteArrayOutputStream;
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

    // ---------- Thư mục ----------

    /** Các thư mục con (một cấp) trong kho, xếp theo tên. */
    static List<File> folders(File root) {
        List<File> out = new ArrayList<>();
        File[] fs = root.listFiles();
        if (fs != null) {
            for (File f : fs) if (f.isDirectory()) out.add(f);
        }
        Collections.sort(out, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return out;
    }

    /** Các tệp PDF/JPG trong thư mục; recursive = true thì lấy cả thư mục con. */
    static List<File> files(File dir, boolean recursive) {
        List<File> out = new ArrayList<>();
        File[] fs = dir.listFiles();
        if (fs == null) return out;
        for (File f : fs) {
            if (f.isDirectory()) {
                if (recursive) out.addAll(files(f, true));
            } else {
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (n.endsWith(".pdf") || n.endsWith(".jpg")) out.add(f);
            }
        }
        return out;
    }

    static int countFiles(File dir) {
        return files(dir, false).size();
    }

    /** Tạo thư mục mới; trả về null nếu tên đã tồn tại hoặc tạo thất bại. */
    static File createFolder(File root, String name) {
        File d = new File(root, name);
        if (d.exists()) return null;
        return d.mkdirs() ? d : null;
    }

    /** Chuyển tệp sang thư mục khác (tự đổi tên nếu trùng). */
    static File move(File f, File destDir) {
        if (f.getParentFile() != null && f.getParentFile().equals(destDir)) return f;
        File target = uniqueFile(destDir, baseOf(f), extOf(f));
        return f.renameTo(target) ? target : null;
    }

    static boolean deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        return f.delete();
    }

    // ---------- Gộp và giảm dung lượng PDF ----------

    /** Gộp nhiều PDF/ảnh theo thứ tự thành một PDF; các trang PDF được giữ nguyên chất lượng. */
    static File mergeToPdf(Context c, List<File> sources, File destDir, String base) throws Exception {
        PDFBoxResourceLoader.init(c.getApplicationContext());
        List<File> temps = new ArrayList<>();
        try {
            PDFMergerUtility m = new PDFMergerUtility();
            for (File s : sources) {
                if (isPdf(s)) {
                    m.addSource(s);
                } else {
                    // Ảnh JPG: chuyển thành PDF 1 trang tạm rồi gộp
                    Bitmap bmp = BitmapFactory.decodeFile(s.getAbsolutePath());
                    if (bmp == null) throw new IllegalStateException("decode " + s.getName());
                    File tmp = File.createTempFile("img", ".pdf", c.getCacheDir());
                    temps.add(tmp);
                    try (OutputStream os = new FileOutputStream(tmp)) {
                        writePdf(bmp, os);
                    }
                    bmp.recycle();
                    m.addSource(tmp);
                }
            }
            File out = uniqueFile(destDir, base, ".pdf");
            m.setDestinationFileName(out.getAbsolutePath());
            m.mergeDocuments(MemoryUsageSetting.setupMainMemoryOnly());
            return out;
        } finally {
            for (File t : temps) t.delete();
        }
    }

    /**
     * Giảm dung lượng: chụp lại từng trang thành ảnh JPEG rồi dựng PDF mới.
     * level 0 = nhỏ nhất, 1 = cân bằng, 2 = chất lượng cao. Văn bản trong PDF sẽ thành ảnh.
     */
    static File compressPdf(Context c, File src, File destDir, String base, int level) throws Exception {
        PDFBoxResourceLoader.init(c.getApplicationContext());
        final float[] scales = {1.6f, 2.0f, 2.8f}; // Hệ số phóng so với kích thước trang (72 điểm/inch)
        final int[] qualities = {55, 70, 82};      // Chất lượng JPEG
        float scale = scales[level];
        int quality = qualities[level];

        File out = uniqueFile(destDir, base, ".pdf");
        try (ParcelFileDescriptor pfd = ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY);
             PdfRenderer renderer = new PdfRenderer(pfd);
             PDDocument doc = new PDDocument()) {
            for (int i = 0; i < renderer.getPageCount(); i++) {
                byte[] jpeg;
                PDRectangle rect;
                PdfRenderer.Page p = renderer.openPage(i);
                try {
                    rect = new PDRectangle(p.getWidth(), p.getHeight());
                    Bitmap bmp = Bitmap.createBitmap(Math.round(p.getWidth() * scale),
                            Math.round(p.getHeight() * scale), Bitmap.Config.ARGB_8888);
                    bmp.eraseColor(0xFFFFFFFF);
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    bmp.compress(Bitmap.CompressFormat.JPEG, quality, bos);
                    bmp.recycle();
                    jpeg = bos.toByteArray();
                } finally {
                    p.close();
                }
                PDImageXObject img = PDImageXObject.createFromByteArray(doc, jpeg, "p" + i);
                PDPage page = new PDPage(rect);
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.drawImage(img, 0, 0, rect.getWidth(), rect.getHeight());
                }
            }
            doc.save(out);
        } catch (Exception e) {
            out.delete();
            throw e;
        }
        return out;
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
