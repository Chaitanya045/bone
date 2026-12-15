// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ai.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;

import org.chromium.base.supplier.MonotonicObservableSupplier;
import org.chromium.base.supplier.ObservableSuppliers;
import org.chromium.base.supplier.SettableMonotonicObservableSupplier;
import org.chromium.bone.ai.core.AiMemoryStore;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.settings.ChromeBaseSettingsFragment;
import org.chromium.components.browser_ui.settings.ChromeBasePreference;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;

/**
 * In-app explorer, editor, and ZIP exporter for Bone AI's app-private filesystem memory
 * ({@code files/ai/memory/}).
 */
@NullMarked
public final class BoneAiMemoryFragment extends ChromeBaseSettingsFragment {
    private final SettableMonotonicObservableSupplier<String> mPageTitle =
            ObservableSuppliers.createMonotonic("AI Memory");
    private final Handler mUi = new Handler(Looper.getMainLooper());
    private @Nullable ActivityResultLauncher<Intent> mExportZipLauncher;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mExportZipLauncher =
                registerForActivityResult(
                        new ActivityResultContracts.StartActivityForResult(),
                        result -> {
                            if (result.getResultCode() != Activity.RESULT_OK
                                    || result.getData() == null) {
                                return;
                            }
                            Uri uri = result.getData().getData();
                            if (uri != null) exportZip(uri);
                        });
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle savedInstanceState, @Nullable String rootKey) {
        rebuildList();
    }

    @Override
    public MonotonicObservableSupplier<String> getPageTitle() {
        return mPageTitle;
    }

    @Override
    public @AnimationType int getAnimationType() {
        return AnimationType.PROPERTY;
    }

    private void rebuildList() {
        Context ctx = getPreferenceManager().getContext();
        PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(ctx);
        AiMemoryStore store = AiMemoryStore.forContext(ctx);

        ChromeBasePreference exportRow = new ChromeBasePreference(ctx);
        exportRow.setTitle("Export All as ZIP");
        exportRow.setSummary("Save values.md, notes, and scratch files");
        exportRow.setOnPreferenceClickListener(
                p -> {
                    if (mExportZipLauncher != null) {
                        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                        intent.addCategory(Intent.CATEGORY_OPENABLE);
                        intent.setType("application/zip");
                        intent.putExtra(Intent.EXTRA_TITLE, "bone-ai-memory.zip");
                        mExportZipLauncher.launch(intent);
                    }
                    return true;
                });
        screen.addPreference(exportRow);

        PreferenceCategory filesCat = new PreferenceCategory(ctx);
        filesCat.setTitle("/memory");
        screen.addPreference(filesCat);

        List<AiMemoryStore.MemoryEntry> entries = store.listFiles(/* includeScratch= */ true);
        for (AiMemoryStore.MemoryEntry entry : entries) {
            ChromeBasePreference row = new ChromeBasePreference(ctx);
            row.setTitle(entry.relativePath);
            row.setSummary(entry.sizeBytes + " B");
            row.setOnPreferenceClickListener(
                    p -> {
                        openFileDialog(store, entry.relativePath);
                        return true;
                    });
            filesCat.addPreference(row);
        }
        setPreferenceScreen(screen);
    }

    private void openFileDialog(AiMemoryStore store, String relPath) {
        Context ctx = getContext();
        String lower = relPath.toLowerCase(Locale.ROOT);
        boolean isImage =
                lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png");
        if (isImage) {
            new AlertDialog.Builder(ctx)
                    .setTitle(relPath)
                    .setMessage("Captured screenshot stored in scratch memory.")
                    .setNeutralButton(
                            "Delete",
                            (d, w) -> {
                                try {
                                    store.deleteFile(relPath);
                                    rebuildList();
                                } catch (IOException ignored) {
                                }
                            })
                    .setPositiveButton("Close", null)
                    .show();
            return;
        }

        String content;
        try {
            content = store.readText(relPath);
        } catch (IOException e) {
            Toast.makeText(ctx, "Could not read file", Toast.LENGTH_SHORT).show();
            return;
        }

        EditText editor = new EditText(ctx);
        editor.setTypeface(Typeface.MONOSPACE);
        editor.setTextSize(12.5f);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setInputType(
                InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setMinLines(8);
        editor.setMaxLines(16);
        editor.setText(content);
        int pad = Math.round(16 * ctx.getResources().getDisplayMetrics().density);
        editor.setPadding(pad, pad / 2, pad, pad / 2);

        AlertDialog.Builder builder =
                new AlertDialog.Builder(ctx)
                        .setTitle("/memory/" + relPath)
                        .setView(editor)
                        .setPositiveButton(
                                "Save",
                                (d, w) -> {
                                    try {
                                        store.writeText(relPath, editor.getText().toString());
                                        rebuildList();
                                        Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show();
                                    } catch (IOException e) {
                                        Toast.makeText(ctx, "Save failed", Toast.LENGTH_SHORT)
                                                .show();
                                    }
                                })
                        .setNegativeButton("Cancel", null);
        if (!"values.md".equals(relPath)) {
            builder.setNeutralButton(
                    "Delete",
                    (d, w) -> {
                        try {
                            store.deleteFile(relPath);
                            rebuildList();
                        } catch (IOException ignored) {
                        }
                    });
        }
        builder.show();
    }

    private void exportZip(Uri uri) {
        Context ctx = getContext();
        Executors.newSingleThreadExecutor()
                .execute(
                        () -> {
                            try (OutputStream out = ctx.getContentResolver().openOutputStream(uri)) {
                                if (out == null) return;
                                int n = AiMemoryStore.forContext(ctx).exportZip(out);
                                mUi.post(
                                        () ->
                                                Toast.makeText(
                                                                ctx,
                                                                "Exported " + n + " files",
                                                                Toast.LENGTH_SHORT)
                                                        .show());
                            } catch (Exception e) {
                                mUi.post(
                                        () ->
                                                Toast.makeText(
                                                                ctx,
                                                                "Export failed: " + e.getMessage(),
                                                                Toast.LENGTH_LONG)
                                                        .show());
                            }
                        });
    }
}
