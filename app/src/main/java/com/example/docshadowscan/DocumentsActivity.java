package com.example.docshadowscan;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SearchView;
import androidx.core.content.FileProvider;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Quản lý tài liệu: thư mục, tìm kiếm, sắp xếp, chọn nhiều tệp
 * (chia sẻ / xóa / chuyển thư mục / gộp PDF), giảm dung lượng PDF.
 */
public class DocumentsActivity extends AppCompatActivity {

    private static final int SORT_NEWEST = 0, SORT_OLDEST = 1, SORT_NAME = 2, SORT_SIZE = 3;

    private MaterialToolbar toolbar;
    private ListView list;
    private View empty;
    private TextView emptyTitle;
    private View progress;
    private SearchView searchView;
    private DocAdapter adapter;

    private File root;                 // Thư mục gốc của kho tài liệu
    private File cur;                  // Thư mục đang xem
    private String query = "";         // Từ khóa tìm kiếm (rỗng = không tìm)
    private int sortMode = SORT_NEWEST;
    private boolean busy = false;      // Đang gộp / nén PDF
    private File exporting;            // File đang chờ người dùng chọn nơi lưu

    // Thứ tự chọn được giữ nguyên để làm thứ tự gộp PDF
    private final Set<File> selected = new LinkedHashSet<>();

    private final SimpleDateFormat dateFmt = new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault());

    private final ActivityResultLauncher<Intent> exportLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
                File src = exporting;
                exporting = null;
                if (src == null || r.getResultCode() != RESULT_OK
                        || r.getData() == null || r.getData().getData() == null) return;
                try {
                    // Sao chép file sang vị trí người dùng vừa chọn
                    FileStore.copyTo(getContentResolver(), src, r.getData().getData());
                    Toast.makeText(this, R.string.msg_exported, Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(this, R.string.msg_export_fail, Toast.LENGTH_SHORT).show();
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_documents);

        root = FileStore.dir(this);
        cur = root;

        toolbar = findViewById(R.id.docToolbar);
        toolbar.inflateMenu(R.menu.docs_menu);
        toolbar.setNavigationOnClickListener(v -> goBack());
        toolbar.setOnMenuItemClickListener(this::onMenu);

        MenuItem searchItem = toolbar.getMenu().findItem(R.id.m_search);
        searchView = (SearchView) searchItem.getActionView();
        searchView.setQueryHint(getString(R.string.search_hint));
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String q) {
                return true;
            }

            @Override
            public boolean onQueryTextChange(String q) {
                query = q == null ? "" : q.trim();
                refresh();
                return true;
            }
        });
        searchItem.setOnActionExpandListener(new MenuItem.OnActionExpandListener() {
            @Override
            public boolean onMenuItemActionExpand(MenuItem item) {
                return true;
            }

            @Override
            public boolean onMenuItemActionCollapse(MenuItem item) {
                query = "";
                refresh();
                return true;
            }
        });

        list = findViewById(R.id.docList);
        empty = findViewById(R.id.docEmpty);
        emptyTitle = findViewById(R.id.docEmptyTitle);
        progress = findViewById(R.id.docProgress);
        adapter = new DocAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> onItemClick(adapter.getItem(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            onItemLongClick(adapter.getItem(pos), v);
            return true;
        });

        // Nút Back: thoát chọn nhiều -> lên thư mục cha -> đóng màn hình
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                goBack();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!cur.exists()) cur = root;
        refresh();
    }

    // ---------- Điều hướng ----------

    private void goBack() {
        if (!selected.isEmpty()) {
            selected.clear();
            refresh();
        } else if (!searchView.isIconified() || !query.isEmpty()) {
            toolbar.getMenu().findItem(R.id.m_search).collapseActionView();
        } else if (!cur.equals(root)) {
            cur = cur.getParentFile();
            refresh();
        } else {
            finish();
        }
    }

    private void onItemClick(File f) {
        if (busy) return;
        if (!selected.isEmpty() && !f.isDirectory()) {
            toggle(f);
        } else if (f.isDirectory()) {
            if (selected.isEmpty()) {
                cur = f;
                refresh();
            }
        } else {
            open(f);
        }
    }

    private void onItemLongClick(File f, View row) {
        if (busy) return;
        if (f.isDirectory()) {
            showFolderMenu(row.findViewById(R.id.docMore), f);
        } else {
            toggle(f);
        }
    }

    private void toggle(File f) {
        if (!selected.remove(f)) selected.add(f);
        refresh();
    }

    // ---------- Dữ liệu hiển thị ----------

    private Comparator<File> comparator() {
        switch (sortMode) {
            case SORT_OLDEST:
                return (a, b) -> Long.compare(a.lastModified(), b.lastModified());
            case SORT_NAME:
                return (a, b) -> a.getName().compareToIgnoreCase(b.getName());
            case SORT_SIZE:
                return (a, b) -> Long.compare(b.length(), a.length());
            default:
                return (a, b) -> Long.compare(b.lastModified(), a.lastModified());
        }
    }

    private void refresh() {
        List<File> items = new ArrayList<>();
        boolean searching = !query.isEmpty();

        if (searching) {
            // Tìm trong toàn bộ kho, kể cả thư mục con
            String q = query.toLowerCase(Locale.ROOT);
            for (File f : FileStore.files(root, true)) {
                if (f.getName().toLowerCase(Locale.ROOT).contains(q)) items.add(f);
            }
            Collections.sort(items, comparator());
        } else {
            List<File> files = FileStore.files(cur, false);
            Collections.sort(files, comparator());
            if (cur.equals(root)) items.addAll(FileStore.folders(root));
            items.addAll(files);
        }

        // Bỏ khỏi danh sách chọn những tệp không còn tồn tại
        for (File s : new ArrayList<>(selected)) if (!s.exists()) selected.remove(s);

        adapter.clear();
        adapter.addAll(items);
        adapter.notifyDataSetChanged();

        boolean has = !items.isEmpty();
        list.setVisibility(has ? View.VISIBLE : View.GONE);
        empty.setVisibility(has ? View.GONE : View.VISIBLE);
        emptyTitle.setText(searching ? R.string.docs_no_result : R.string.docs_empty);

        updateToolbar();
    }

    private void updateToolbar() {
        boolean sel = !selected.isEmpty();
        Menu m = toolbar.getMenu();
        m.findItem(R.id.m_search).setVisible(!sel);
        m.findItem(R.id.m_sort).setVisible(!sel);
        m.findItem(R.id.m_newfolder).setVisible(!sel && cur.equals(root) && query.isEmpty());
        m.findItem(R.id.m_share).setVisible(sel);
        m.findItem(R.id.m_move).setVisible(sel);
        m.findItem(R.id.m_delete).setVisible(sel);
        m.findItem(R.id.m_selectall).setVisible(sel);
        m.findItem(R.id.m_merge).setVisible(sel && selected.size() >= 2);

        if (sel) {
            toolbar.setTitle(getString(R.string.sel_count, selected.size()));
            toolbar.setSubtitle(null);
            toolbar.setNavigationIcon(R.drawable.ic_close);
        } else {
            toolbar.setTitle(R.string.docs_title);
            toolbar.setSubtitle(cur.equals(root) ? null : cur.getName());
            toolbar.setNavigationIcon(R.drawable.ic_arrow_back);
        }
    }

    private Uri uriOf(File f) {
        return FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
    }

    // ---------- Menu thanh công cụ ----------

    private boolean onMenu(MenuItem item) {
        if (busy) return true;
        int id = item.getItemId();
        if (id == R.id.m_sort) {
            showSortDialog();
        } else if (id == R.id.m_newfolder) {
            askNewFolder(null);
        } else if (id == R.id.m_share) {
            shareSelected();
        } else if (id == R.id.m_merge) {
            askMerge();
        } else if (id == R.id.m_move) {
            showMoveDialog();
        } else if (id == R.id.m_delete) {
            confirmDeleteSelected();
        } else if (id == R.id.m_selectall) {
            for (int i = 0; i < adapter.getCount(); i++) {
                File f = adapter.getItem(i);
                if (!f.isDirectory()) selected.add(f);
            }
            refresh();
        }
        return true;
    }

    private void showSortDialog() {
        String[] labels = {
                getString(R.string.sort_newest), getString(R.string.sort_oldest),
                getString(R.string.sort_name), getString(R.string.sort_size)};
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.act_sort)
                .setSingleChoiceItems(labels, sortMode, (d, which) -> {
                    sortMode = which;
                    d.dismiss();
                    refresh();
                })
                .show();
    }

    // ---------- Thư mục ----------

    /** Hỏi tên thư mục mới; sau khi tạo xong thì gọi onCreated (có thể null). */
    private void askNewFolder(java.util.function.Consumer<File> onCreated) {
        View content = getLayoutInflater().inflate(R.layout.dialog_name, null);
        final EditText input = content.findViewById(R.id.nameInput);
        input.setText(R.string.folder_default);
        input.selectAll();
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.folder_name_title)
                .setView(content)
                .setNegativeButton(R.string.dlg_cancel, null)
                .setPositiveButton(R.string.dlg_ok, (d, w) -> {
                    String name = FileStore.sanitize(String.valueOf(input.getText()),
                            getString(R.string.folder_default));
                    // Tạo thư mục con trong kho tài liệu
                    File dir = FileStore.createFolder(root, name);
                    if (dir == null) {
                        Toast.makeText(this, R.string.folder_exists, Toast.LENGTH_SHORT).show();
                    } else if (onCreated != null) {
                        onCreated.accept(dir);
                    } else {
                        refresh();
                    }
                })
                .show();
    }

    private void showFolderMenu(View anchor, File folder) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 0, 0, R.string.act_open);
        menu.getMenu().add(0, 1, 1, R.string.act_rename);
        menu.getMenu().add(0, 2, 2, R.string.act_delete);
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 0:
                    cur = folder;
                    refresh();
                    break;
                case 1:
                    renameFolder(folder);
                    break;
                case 2:
                    confirmDeleteFolder(folder);
                    break;
            }
            return true;
        });
        menu.show();
    }

    private void renameFolder(File folder) {
        View content = getLayoutInflater().inflate(R.layout.dialog_name, null);
        final EditText input = content.findViewById(R.id.nameInput);
        input.setText(folder.getName());
        input.selectAll();
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.act_rename)
                .setView(content)
                .setNegativeButton(R.string.dlg_cancel, null)
                .setPositiveButton(R.string.dlg_ok, (d, w) -> {
                    String name = FileStore.sanitize(String.valueOf(input.getText()), folder.getName());
                    File target = new File(folder.getParentFile(), name);
                    // Đổi tên thư mục; báo lỗi nếu tên đã tồn tại
                    if (target.exists() || !folder.renameTo(target)) {
                        Toast.makeText(this, R.string.msg_rename_fail, Toast.LENGTH_SHORT).show();
                    } else {
                        refresh();
                    }
                })
                .show();
    }

    private void confirmDeleteFolder(File folder) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.act_delete)
                .setMessage(getString(R.string.msg_confirm_delete_folder, folder.getName()))
                .setNegativeButton(R.string.dlg_cancel, null)
                .setPositiveButton(R.string.act_delete, (d, w) -> {
                    // Xóa thư mục và toàn bộ tệp bên trong khỏi kho của app
                    if (FileStore.deleteRecursive(folder)) refresh();
                    else Toast.makeText(this, R.string.msg_delete_fail, Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    // ---------- Thao tác trên nhiều tệp ----------

    private void shareSelected() {
        ArrayList<Uri> uris = new ArrayList<>();
        boolean allPdf = true;
        for (File f : selected) {
            uris.add(uriOf(f));
            if (!FileStore.isPdf(f)) allPdf = false;
        }
        Intent send;
        if (uris.size() == 1) {
            send = new Intent(Intent.ACTION_SEND);
            send.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        } else {
            send = new Intent(Intent.ACTION_SEND_MULTIPLE);
            send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        }
        send.setType(allPdf ? "application/pdf" : "*/*");
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, getString(R.string.share_title)));
    }

    private void confirmDeleteSelected() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.act_delete)
                .setMessage(getString(R.string.msg_confirm_delete_n, selected.size()))
                .setNegativeButton(R.string.dlg_cancel, null)
                .setPositiveButton(R.string.act_delete, (d, w) -> {
                    boolean failed = false;
                    // Xóa từng file đã chọn khỏi kho của app
                    for (File f : new ArrayList<>(selected)) {
                        if (!f.delete()) failed = true;
                    }
                    selected.clear();
                    if (failed) Toast.makeText(this, R.string.msg_delete_fail, Toast.LENGTH_SHORT).show();
                    refresh();
                })
                .show();
    }

    private void showMoveDialog() {
        final List<File> dests = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        dests.add(root);
        labels.add(getString(R.string.move_root));
        for (File d : FileStore.folders(root)) {
            dests.add(d);
            labels.add(d.getName());
        }
        labels.add(getString(R.string.move_new_folder));

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.move_to_title)
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which == dests.size()) {
                        askNewFolder(dir -> moveSelectedTo(dir));
                    } else {
                        moveSelectedTo(dests.get(which));
                    }
                })
                .show();
    }

    private void moveSelectedTo(File dest) {
        int n = 0;
        // Chuyển các file đã chọn sang thư mục đích
        for (File f : new ArrayList<>(selected)) {
            if (FileStore.move(f, dest) != null) n++;
        }
        selected.clear();
        Toast.makeText(this, getString(R.string.msg_moved, n), Toast.LENGTH_SHORT).show();
        refresh();
    }

    // ---------- Gộp PDF ----------

    private void askMerge() {
        final List<File> sources = new ArrayList<>(selected);
        StringBuilder order = new StringBuilder();
        for (int i = 0; i < sources.size(); i++) {
            order.append(i + 1).append(". ").append(sources.get(i).getName()).append('\n');
        }
        View content = getLayoutInflater().inflate(R.layout.dialog_name, null);
        final EditText input = content.findViewById(R.id.nameInput);
        input.setText(FileStore.baseOf(sources.get(0)) + "_gop");
        input.selectAll();

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.merge_title)
                .setMessage(getString(R.string.merge_order, order.toString().trim()))
                .setView(content)
                .setNegativeButton(R.string.dlg_cancel, null)
                .setPositiveButton(R.string.dlg_ok, (d, w) -> {
                    String base = FileStore.sanitize(String.valueOf(input.getText()), "gop");
                    runMerge(sources, base);
                })
                .show();
    }

    private void runMerge(final List<File> sources, final String base) {
        setBusy(true);
        final File dest = cur;
        new Thread(() -> {
            File out = null;
            try {
                // Gộp các file theo thứ tự đã chọn thành một PDF mới
                out = FileStore.mergeToPdf(this, sources, dest, base);
            } catch (Throwable e) {
                out = null;
            }
            final File result = out;
            runOnUiThread(() -> {
                setBusy(false);
                if (result != null) {
                    selected.clear();
                    Toast.makeText(this, getString(R.string.msg_merged, result.getName()),
                            Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, R.string.msg_merge_fail, Toast.LENGTH_LONG).show();
                }
                refresh();
            });
        }).start();
    }

    // ---------- Giảm dung lượng PDF ----------

    private void askCompress(final File f) {
        String[] levels = {
                getString(R.string.compress_low), getString(R.string.compress_mid),
                getString(R.string.compress_high)};
        final int[] choice = {1};
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.compress_title)
                .setMessage(R.string.compress_note)
                .setSingleChoiceItems(levels, 1, (d, which) -> choice[0] = which)
                .setNegativeButton(R.string.dlg_cancel, null)
                .setPositiveButton(R.string.dlg_ok, (d, w) -> runCompress(f, choice[0]))
                .show();
    }

    private void runCompress(final File src, final int level) {
        setBusy(true);
        new Thread(() -> {
            File out = null;
            try {
                // Dựng lại PDF từ ảnh JPEG nén của từng trang, lưu thành file mới
                out = FileStore.compressPdf(this, src, src.getParentFile(),
                        FileStore.baseOf(src) + "_nho", level);
            } catch (Throwable e) {
                out = null;
            }
            final File result = out;
            runOnUiThread(() -> {
                setBusy(false);
                if (result == null) {
                    Toast.makeText(this, R.string.msg_compress_fail, Toast.LENGTH_LONG).show();
                } else if (result.length() >= src.length()) {
                    // Bản nén không nhỏ hơn bản gốc thì bỏ đi
                    result.delete();
                    Toast.makeText(this, R.string.msg_compress_bigger, Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, getString(R.string.msg_compressed,
                            Formatter.formatShortFileSize(this, src.length()),
                            Formatter.formatShortFileSize(this, result.length())),
                            Toast.LENGTH_LONG).show();
                }
                refresh();
            });
        }).start();
    }

    private void setBusy(boolean b) {
        busy = b;
        progress.setVisibility(b ? View.VISIBLE : View.GONE);
    }

    // ---------- Menu thao tác từng tệp ----------

    private void showMenu(View anchor, File f) {
        if (busy) return;
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 0, 0, R.string.act_open);
        menu.getMenu().add(0, 1, 1, R.string.act_share);
        menu.getMenu().add(0, 2, 2, R.string.act_rename);
        menu.getMenu().add(0, 3, 3, R.string.act_export);
        if (FileStore.isPdf(f)) menu.getMenu().add(0, 5, 4, R.string.act_compress);
        menu.getMenu().add(0, 4, 5, R.string.act_delete);
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 0: open(f); break;
                case 1: share(f); break;
                case 2: rename(f); break;
                case 3: export(f); break;
                case 4: confirmDelete(f); break;
                case 5: askCompress(f); break;
            }
            return true;
        });
        menu.show();
    }

    private void open(File f) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uriOf(f), FileStore.mimeOf(f));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.msg_no_viewer, Toast.LENGTH_SHORT).show();
        }
    }

    private void share(File f) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType(FileStore.mimeOf(f));
        send.putExtra(Intent.EXTRA_STREAM, uriOf(f));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, getString(R.string.share_title)));
    }

    private void rename(File f) {
        View content = getLayoutInflater().inflate(R.layout.dialog_name, null);
        final EditText input = content.findViewById(R.id.nameInput);
        input.setText(FileStore.baseOf(f));
        input.selectAll();

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.act_rename)
                .setView(content)
                .setNegativeButton(R.string.dlg_cancel, null)
                .setPositiveButton(R.string.dlg_ok, (d, w) -> {
                    String base = FileStore.sanitize(String.valueOf(input.getText()), FileStore.baseOf(f));
                    // Đổi tên file trong kho; báo lỗi nếu tên đã tồn tại
                    File renamed = FileStore.rename(f, base);
                    if (renamed == null) {
                        Toast.makeText(this, R.string.msg_rename_fail, Toast.LENGTH_SHORT).show();
                    } else {
                        refresh();
                    }
                })
                .show();
    }

    private void export(File f) {
        exporting = f;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(FileStore.mimeOf(f));
        i.putExtra(Intent.EXTRA_TITLE, f.getName());
        exportLauncher.launch(i);
    }

    private void confirmDelete(File f) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.act_delete)
                .setMessage(getString(R.string.msg_confirm_delete, f.getName()))
                .setNegativeButton(R.string.dlg_cancel, null)
                .setPositiveButton(R.string.act_delete, (d, w) -> {
                    // Xóa file khỏi kho tài liệu của app
                    if (f.delete()) refresh();
                    else Toast.makeText(this, R.string.msg_delete_fail, Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    // ---------- Adapter ----------

    private class DocAdapter extends ArrayAdapter<File> {
        DocAdapter() {
            super(DocumentsActivity.this, R.layout.item_doc, new ArrayList<>());
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView != null ? convertView
                    : getLayoutInflater().inflate(R.layout.item_doc, parent, false);
            File f = getItem(position);
            ImageView icon = v.findViewById(R.id.docIcon);
            TextView meta = v.findViewById(R.id.docMeta);

            if (f.isDirectory()) {
                icon.setImageResource(R.drawable.ic_folder_row);
                icon.setBackgroundResource(R.drawable.bg_icon_folder);
                meta.setText(getString(R.string.folder_meta, FileStore.countFiles(f)));
                ((MaterialCardView) v).setChecked(false);
                v.findViewById(R.id.docMore).setOnClickListener(b -> showFolderMenu(b, f));
            } else {
                boolean pdf = FileStore.isPdf(f);
                icon.setImageResource(pdf ? R.drawable.ic_file_pdf_row : R.drawable.ic_file_img_row);
                icon.setBackgroundResource(pdf ? R.drawable.bg_icon_pdf : R.drawable.bg_icon_img);

                StringBuilder sb = new StringBuilder(pdf ? "PDF" : "JPG");
                sb.append(" · ").append(dateFmt.format(new Date(f.lastModified())))
                        .append(" · ").append(Formatter.formatShortFileSize(getContext(), f.length()));
                // Khi đang tìm kiếm, hiện thêm thư mục chứa tệp
                if (!query.isEmpty() && !f.getParentFile().equals(root)) {
                    sb.append(" · ").append(f.getParentFile().getName());
                }
                meta.setText(sb.toString());
                ((MaterialCardView) v).setChecked(selected.contains(f));
                v.findViewById(R.id.docMore).setOnClickListener(b -> showMenu(b, f));
            }
            ((TextView) v.findViewById(R.id.docName)).setText(f.getName());
            return v;
        }
    }
}
