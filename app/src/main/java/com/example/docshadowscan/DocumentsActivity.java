package com.example.docshadowscan;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

/** Danh sách tài liệu đã lưu: mở, chia sẻ, đổi tên, xuất ra nơi khác, xóa. */
public class DocumentsActivity extends AppCompatActivity {

    private ListView list;
    private View empty;
    private DocAdapter adapter;
    private File exporting; // File đang chờ người dùng chọn nơi lưu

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

        MaterialToolbar toolbar = findViewById(R.id.docToolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        list = findViewById(R.id.docList);
        empty = findViewById(R.id.docEmpty);
        adapter = new DocAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> open(adapter.getItem(pos)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        adapter.clear();
        adapter.addAll(FileStore.list(this));
        adapter.notifyDataSetChanged();
        boolean has = !adapter.isEmpty();
        list.setVisibility(has ? View.VISIBLE : View.GONE);
        empty.setVisibility(has ? View.GONE : View.VISIBLE);
    }

    private Uri uriOf(File f) {
        return FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
    }

    // ---------- Menu thao tác ----------

    private void showMenu(View anchor, File f) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 0, 0, R.string.act_open);
        menu.getMenu().add(0, 1, 1, R.string.act_share);
        menu.getMenu().add(0, 2, 2, R.string.act_rename);
        menu.getMenu().add(0, 3, 3, R.string.act_export);
        menu.getMenu().add(0, 4, 4, R.string.act_delete);
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 0: open(f); break;
                case 1: share(f); break;
                case 2: rename(f); break;
                case 3: export(f); break;
                case 4: confirmDelete(f); break;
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
            boolean pdf = FileStore.isPdf(f);

            ImageView icon = v.findViewById(R.id.docIcon);
            icon.setImageResource(pdf ? R.drawable.ic_file_pdf_row : R.drawable.ic_file_img_row);
            icon.setBackgroundResource(pdf ? R.drawable.bg_icon_pdf : R.drawable.bg_icon_img);

            ((TextView) v.findViewById(R.id.docName)).setText(f.getName());
            ((TextView) v.findViewById(R.id.docMeta)).setText(
                    (pdf ? "PDF" : "JPG") + " · " + dateFmt.format(new Date(f.lastModified()))
                            + " · " + Formatter.formatShortFileSize(getContext(), f.length()));

            v.findViewById(R.id.docMore).setOnClickListener(b -> showMenu(b, f));
            return v;
        }
    }
}
