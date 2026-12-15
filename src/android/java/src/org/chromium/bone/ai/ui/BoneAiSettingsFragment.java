// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ai.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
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
import org.chromium.bone.ai.core.AiProviderClient;
import org.chromium.bone.ai.core.BoneAiPrefs;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.settings.ChromeBaseSettingsFragment;
import org.chromium.chrome.browser.settings.SettingsNavigationFactory;
import org.chromium.components.browser_ui.settings.ChromeBasePreference;
import org.chromium.components.browser_ui.settings.ChromeSwitchPreference;

import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;

/**
 * Settings -> AI Agent screen.
 *
 * <p>Disabled by default and never shown during onboarding. Supports OpenCode Go (single API key)
 * and OpenRouter (single API key), live vision+tool model discovery, in-app private memory
 * exploration, and Android SAF ZIP export.
 */
@NullMarked
public final class BoneAiSettingsFragment extends ChromeBaseSettingsFragment {
    private final SettableMonotonicObservableSupplier<String> mPageTitle =
            ObservableSuppliers.createMonotonic("AI Agent");
    private final Handler mUi = new Handler(Looper.getMainLooper());
    private final AiProviderClient mClient = new AiProviderClient();

    private @Nullable ActivityResultLauncher<Intent> mExportZipLauncher;
    private @Nullable ChromeSwitchPreference mEnableSwitch;
    private @Nullable ChromeBasePreference mProviderPref;
    private @Nullable ChromeBasePreference mKeyPref;
    private @Nullable ChromeBasePreference mModelPref;
    private @Nullable ChromeBasePreference mMemoryPref;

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
                            if (uri != null) exportZipToUri(uri);
                        });
    }

    @Override
    public void onCreatePreferences(@Nullable Bundle savedInstanceState, @Nullable String rootKey) {
        Context ctx = getPreferenceManager().getContext();
        PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(ctx);

        mEnableSwitch = new ChromeSwitchPreference(ctx);
        mEnableSwitch.setKey("bone_ai_enable");
        mEnableSwitch.setTitle("Enable AI Agent");
        mEnableSwitch.setSummary(
                "Off by default. Replaces the QR button on the dock (QR stays on + long-press).");
        mEnableSwitch.setPersistent(false);
        mEnableSwitch.setChecked(BoneAiPrefs.isEnabled(ctx));
        mEnableSwitch.setOnPreferenceChangeListener(
                (pref, newVal) -> {
                    BoneAiPrefs.setEnabled(ctx, Boolean.TRUE.equals(newVal));
                    return true;
                });
        screen.addPreference(mEnableSwitch);

        PreferenceCategory provCat = new PreferenceCategory(ctx);
        provCat.setTitle("Provider & Model");
        screen.addPreference(provCat);

        mProviderPref = new ChromeBasePreference(ctx);
        mProviderPref.setKey("bone_ai_provider");
        mProviderPref.setTitle("Provider");
        mProviderPref.setOnPreferenceClickListener(
                p -> {
                    showProviderDialog();
                    return true;
                });
        provCat.addPreference(mProviderPref);

        mKeyPref = new ChromeBasePreference(ctx);
        mKeyPref.setKey("bone_ai_api_key");
        mKeyPref.setTitle("API Key");
        mKeyPref.setOnPreferenceClickListener(
                p -> {
                    showApiKeyDialog();
                    return true;
                });
        provCat.addPreference(mKeyPref);

        mModelPref = new ChromeBasePreference(ctx);
        mModelPref.setKey("bone_ai_model");
        mModelPref.setTitle("Model");
        mModelPref.setOnPreferenceClickListener(
                p -> {
                    showModelPickerDialog();
                    return true;
                });
        provCat.addPreference(mModelPref);

        PreferenceCategory memCat = new PreferenceCategory(ctx);
        memCat.setTitle("Private Memory");
        screen.addPreference(memCat);

        mMemoryPref = new ChromeBasePreference(ctx);
        mMemoryPref.setKey("bone_ai_memory_explore");
        mMemoryPref.setTitle("Explore Memory Files");
        mMemoryPref.setOnPreferenceClickListener(
                p -> {
                    SettingsNavigationFactory.createSettingsNavigation(ctx)
                            .startSettings(ctx, BoneAiMemoryFragment.class);
                    return true;
                });
        memCat.addPreference(mMemoryPref);

        ChromeBasePreference exportPref = new ChromeBasePreference(ctx);
        exportPref.setKey("bone_ai_memory_export");
        exportPref.setTitle("Export Memory (.zip)");
        exportPref.setSummary("Save all notes and values.md from app-private storage");
        exportPref.setOnPreferenceClickListener(
                p -> {
                    launchExportZip();
                    return true;
                });
        memCat.addPreference(exportPref);

        setPreferenceScreen(screen);
        refreshSummaries();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshSummaries();
    }

    @Override
    public MonotonicObservableSupplier<String> getPageTitle() {
        return mPageTitle;
    }

    @Override
    public @AnimationType int getAnimationType() {
        return AnimationType.PROPERTY;
    }

    private void refreshSummaries() {
        Context ctx = getContext();
        String provider = BoneAiPrefs.getProvider(ctx);
        boolean isOr = BoneAiPrefs.PROVIDER_OPENROUTER.equals(provider);
        if (mEnableSwitch != null) mEnableSwitch.setChecked(BoneAiPrefs.isEnabled(ctx));
        if (mProviderPref != null) {
            mProviderPref.setSummary(isOr ? "OpenRouter" : "OpenCode Go");
        }
        if (mKeyPref != null) {
            mKeyPref.setTitle(isOr ? "OpenRouter API Key" : "OpenCode Go API Key");
            mKeyPref.setSummary(BoneAiPrefs.maskedKey(BoneAiPrefs.getApiKey(ctx, provider)));
        }
        if (mModelPref != null) {
            mModelPref.setSummary(BoneAiPrefs.getModel(ctx, provider));
        }
        if (mMemoryPref != null) {
            List<AiMemoryStore.MemoryEntry> files = AiMemoryStore.forContext(ctx).listFiles(true);
            long totalBytes = 0;
            for (AiMemoryStore.MemoryEntry e : files) totalBytes += e.sizeBytes;
            mMemoryPref.setSummary(
                    files.size()
                            + (files.size() == 1 ? " file · " : " files · ")
                            + formatSize(totalBytes));
        }
    }

    private void showProviderDialog() {
        Context ctx = getContext();
        String[] labels = new String[] {"OpenCode Go", "OpenRouter"};
        String[] values =
                new String[] {BoneAiPrefs.PROVIDER_OPENCODE_GO, BoneAiPrefs.PROVIDER_OPENROUTER};
        int checked =
                BoneAiPrefs.PROVIDER_OPENROUTER.equals(BoneAiPrefs.getProvider(ctx)) ? 1 : 0;
        new AlertDialog.Builder(ctx)
                .setTitle("AI Provider")
                .setSingleChoiceItems(
                        labels,
                        checked,
                        (dialog, which) -> {
                            BoneAiPrefs.setProvider(ctx, values[which]);
                            refreshSummaries();
                            dialog.dismiss();
                        })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showApiKeyDialog() {
        Context ctx = getContext();
        String provider = BoneAiPrefs.getProvider(ctx);
        boolean isOr = BoneAiPrefs.PROVIDER_OPENROUTER.equals(provider);
        EditText input = new EditText(ctx);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint(isOr ? "sk-or-v1-..." : "sk-...");
        input.setText(BoneAiPrefs.getApiKey(ctx, provider));
        int pad = Math.round(20 * ctx.getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad / 2, pad, pad / 2);

        new AlertDialog.Builder(ctx)
                .setTitle(isOr ? "OpenRouter API Key" : "OpenCode Go API Key")
                .setMessage(
                        isOr
                                ? "Stored privately on this device. Sent only to openrouter.ai."
                                : "Stored privately on this device. Sent only to opencode.ai.")
                .setView(input)
                .setPositiveButton(
                        "Save",
                        (d, w) -> {
                            BoneAiPrefs.setApiKey(ctx, provider, input.getText().toString());
                            refreshSummaries();
                        })
                .setNeutralButton(
                        "Clear",
                        (d, w) -> {
                            BoneAiPrefs.setApiKey(ctx, provider, "");
                            refreshSummaries();
                        })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showModelPickerDialog() {
        Context ctx = getContext();
        String provider = BoneAiPrefs.getProvider(ctx);
        Toast.makeText(ctx, "Fetching vision + tool models…", Toast.LENGTH_SHORT).show();
        Executors.newSingleThreadExecutor()
                .execute(
                        () -> {
                            try {
                                List<AiProviderClient.ModelInfo> models =
                                        mClient.fetchModels(provider, false);
                                mUi.post(() -> displayModelList(provider, models));
                            } catch (Exception e) {
                                mUi.post(() -> showCustomModelDialog(provider));
                            }
                        });
    }

    private void displayModelList(String provider, List<AiProviderClient.ModelInfo> models) {
        if (!isAdded()) return;
        Context ctx = getContext();
        if (models.isEmpty()) {
            showCustomModelDialog(provider);
            return;
        }
        String current = BoneAiPrefs.getModel(ctx, provider);
        int limit = Math.min(models.size(), 40);
        String[] labels = new String[limit];
        int checked = -1;
        for (int i = 0; i < limit; i++) {
            AiProviderClient.ModelInfo m = models.get(i);
            labels[i] = m.displayLabel();
            if (m.id.equals(current)) checked = i;
        }
        new AlertDialog.Builder(ctx)
                .setTitle("Select Model (Vision + Tools)")
                .setSingleChoiceItems(
                        labels,
                        checked,
                        (dialog, which) -> {
                            BoneAiPrefs.setModel(ctx, provider, models.get(which).id);
                            refreshSummaries();
                            dialog.dismiss();
                        })
                .setNeutralButton("Custom ID…", (d, w) -> showCustomModelDialog(provider))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showCustomModelDialog(String provider) {
        if (!isAdded()) return;
        Context ctx = getContext();
        EditText input = new EditText(ctx);
        input.setSingleLine(true);
        input.setText(BoneAiPrefs.getModel(ctx, provider));
        new AlertDialog.Builder(ctx)
                .setTitle("Model ID")
                .setView(input)
                .setPositiveButton(
                        "Save",
                        (d, w) -> {
                            String id = input.getText().toString().trim();
                            if (!id.isEmpty()) {
                                BoneAiPrefs.setModel(ctx, provider, id);
                                refreshSummaries();
                            }
                        })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void launchExportZip() {
        if (mExportZipLauncher == null) return;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE, "bone-ai-memory.zip");
        mExportZipLauncher.launch(intent);
    }

    private void exportZipToUri(Uri uri) {
        Context ctx = getContext();
        Executors.newSingleThreadExecutor()
                .execute(
                        () -> {
                            try (OutputStream out = ctx.getContentResolver().openOutputStream(uri)) {
                                if (out == null) throw new IllegalStateException("Cannot open URI");
                                int count = AiMemoryStore.forContext(ctx).exportZip(out);
                                mUi.post(
                                        () ->
                                                Toast.makeText(
                                                                ctx,
                                                                "Exported " + count + " files",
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

    private static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
