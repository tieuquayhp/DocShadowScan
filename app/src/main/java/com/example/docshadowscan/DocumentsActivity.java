package com.example.docshadowscan;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

/** Danh sách tài liệu đã lưu: mở, chia sẻ, đổi tên, xuất ra nơi khác, xóa. */
public class DocumentsActivity extends AppCompatActivity {

    private ListView list;
    private TextView empty;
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
        setTitle(R.string.docs_title);
        if (getSupportActionBar() != null) getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        list = findViewById(R.id.docList);
        empty = findViewById(R.id.docEmpty);
        adapter = new DocAdapter();
        list.setAdapter(adapter);
        list.setEmptyView(empty);
        list.setOnItemClickListener((p, v, pos, id) -> showActions(adapter.getItem(pos)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void refresh() {
        adapter.clear();
        adapter.addAll(FileStore.list(this));
        adapter.notifyDataSetChanged();
    }

    private Uri uriOf(File f) {
        return FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
    }

    // ---------- Menu thao tác ----------

    private void showActions(File f) {
        String[] items = {
                getString(R.string.act_open),
                getString(R.string.act_share),
                getString(R.string.act_rename),
                getString(R.string.act_export),
                getString(R.string.act_delete)};
        new AlertDialog.Builder(this)
                .setTitle(f.getName())
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: open(f); break;
                        case 1: share(f); break;
                        case 2: rename(f); break;
                        case 3: export(f); break;
                        case 4: confirmDelete(f); break;
                    }
                })
                .show();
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
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(FileStore.baseOf(f));
        input.selectAll();
        FrameLayout box = new FrameLayout(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input);

        new AlertDialog.Builder(this)
                .setTitle(R.string.act_rename)
                .setView(box)
                .setNegativeButton(R.string.dlg_cancel, null)
                .setPositiveButton(R.string.dlg_ok, (d, w) -> {
                    String base = FileStore.sanitize(input.getText().toString(), FileStore.baseOf(f));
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
        new AlertDialog.Builder(this)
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
            super(DocumentsActivity.this, android.R.layout.simple_list_item_2, new ArrayList<>());
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView != null ? convertView
                    : getLayoutInflater().inflate(android.R.layout.simple_list_item_2, parent, false);
            File f = getItem(position);
            TextView t1 = v.findViewById(android.R.id.text1);
            TextView t2 = v.findViewById(android.R.id.text2);
            t1.setText(f.getName());
            String type = FileStore.isPdf(f) ? "PDF" : "JPG";
            t2.setText(type + " · " + dateFmt.format(new Date(f.lastModified()))
                    + " · " + Formatter.formatShortFileSize(getContext(), f.length()));
            return v;
        }
    }
}
