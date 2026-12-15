// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ai.core;

import android.content.Context;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Bruv-style persistent filesystem memory rooted in app-private storage ({@code files/ai/memory/}).
 *
 * <p>Zero Chromium dependencies so the agent core can be extracted into a standalone app later.
 */
@NullMarked
public final class AiMemoryStore {
    public static final String DEFAULT_VALUES =
            "# Values & Preferences\n"
                    + "(Standing user preferences and rules go here. Never store passwords, card"
                    + " numbers, or 2FA codes.)\n";

    private static final int INLINE_VALUES_LIMIT = 2048;
    private static final int MAX_SYNC_FILE_BYTES = 512 * 1024;

    public static final class MemoryEntry {
        public final String relativePath;
        public final long sizeBytes;
        public final long lastModifiedMs;

        public MemoryEntry(String relativePath, long sizeBytes, long lastModifiedMs) {
            this.relativePath = relativePath;
            this.sizeBytes = sizeBytes;
            this.lastModifiedMs = lastModifiedMs;
        }
    }

    private final File mRoot;

    public AiMemoryStore(File rootDir) {
        mRoot = rootDir;
        ensureLayout();
    }

    public static AiMemoryStore forContext(Context context) {
        File dir = new File(new File(context.getApplicationContext().getFilesDir(), "ai"), "memory");
        return new AiMemoryStore(dir);
    }

    public File rootDir() {
        return mRoot;
    }

    public synchronized void ensureLayout() {
        new File(mRoot, "notes").mkdirs();
        new File(mRoot, "scratch").mkdirs();
        File values = new File(mRoot, "values.md");
        if (!values.exists()) {
            try {
                writeBytesRaw(values, DEFAULT_VALUES.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
            }
        }
    }

    /** Resolves a virtual path (e.g. {@code /memory/notes/travel.md} or {@code values.md}). */
    public File resolveSafe(String virtualPath) throws IOException {
        String clean = virtualPath.trim();
        if (clean.startsWith("/memory/")) {
            clean = clean.substring("/memory/".length());
        } else if (clean.equals("/memory") || clean.equals("/")) {
            clean = "";
        } else if (clean.startsWith("/")) {
            clean = clean.substring(1);
        }
        File rootCanon = mRoot.getCanonicalFile();
        File target = clean.isEmpty() ? rootCanon : new File(rootCanon, clean).getCanonicalFile();
        String rootPrefix = rootCanon.getPath();
        String targetPath = target.getPath();
        if (!targetPath.equals(rootPrefix) && !targetPath.startsWith(rootPrefix + File.separator)) {
            throw new SecurityException("Path escapes memory root: " + virtualPath);
        }
        return target;
    }

    public synchronized String readText(String virtualPath) throws IOException {
        File f = resolveSafe(virtualPath);
        if (!f.isFile()) return "";
        return new String(readBytesRaw(f), StandardCharsets.UTF_8);
    }

    public synchronized void writeText(String virtualPath, String content) throws IOException {
        File f = resolveSafe(virtualPath);
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        writeBytesRaw(f, content.getBytes(StandardCharsets.UTF_8));
    }

    public synchronized boolean deleteFile(String virtualPath) throws IOException {
        File f = resolveSafe(virtualPath);
        if (!f.exists() || f.equals(mRoot.getCanonicalFile())) return false;
        return f.delete();
    }

    public synchronized List<MemoryEntry> listFiles(boolean includeScratch) {
        ensureLayout();
        List<MemoryEntry> out = new ArrayList<>();
        collectEntries(mRoot, "", includeScratch, out);
        Collections.sort(out, Comparator.comparing(e -> e.relativePath));
        return out;
    }

    private void collectEntries(
            File dir, String prefix, boolean includeScratch, List<MemoryEntry> out) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            String rel = prefix.isEmpty() ? child.getName() : prefix + "/" + child.getName();
            if (child.isDirectory()) {
                if (!includeScratch && "scratch".equals(rel)) continue;
                collectEntries(child, rel, includeScratch, out);
            } else if (child.isFile()) {
                out.add(new MemoryEntry(rel, child.length(), child.lastModified()));
            }
        }
    }

    /**
     * Builds the startup memory section for the system prompt: lists all markdown notes and
     * inlines {@code values.md} directly when short so the agent does not waste Turn 1 reading it.
     */
    public synchronized String buildPromptMemorySection() {
        ensureLayout();
        StringBuilder sb = new StringBuilder();
        List<MemoryEntry> entries = listFiles(/* includeScratch= */ false);
        if (entries.isEmpty()) {
            sb.append("/memory has no notes yet.\n");
            return sb.toString();
        }
        for (MemoryEntry e : entries) {
            if (!e.relativePath.endsWith(".md")) continue;
            String title = extractTitle(e.relativePath);
            sb.append("- /memory/").append(e.relativePath);
            if (!title.isEmpty()) sb.append(": ").append(title);
            sb.append('\n');
        }
        try {
            String values = readText("values.md").trim();
            if (!values.isEmpty() && values.length() <= INLINE_VALUES_LIMIT) {
                sb.append("\n### Current /memory/values.md\n").append(values).append('\n');
            }
        } catch (IOException ignored) {
        }
        return sb.toString();
    }

    private String extractTitle(String rel) {
        try {
            String text = readText(rel);
            for (String line : text.split("\n")) {
                String t = line.trim();
                if (t.startsWith("# ")) return t.substring(2).trim();
            }
        } catch (IOException ignored) {
        }
        return "";
    }

    /** Snapshots UTF-8 text files under {@code /memory/} to hydrate the in-memory V8 sandbox FS. */
    public synchronized Map<String, String> snapshotTextFiles() {
        ensureLayout();
        Map<String, String> out = new LinkedHashMap<>();
        for (MemoryEntry e : listFiles(/* includeScratch= */ true)) {
            if (e.sizeBytes > MAX_SYNC_FILE_BYTES) continue;
            // Skip binary images (screenshots) when hydrating text VFS.
            String lower = e.relativePath.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")) {
                continue;
            }
            try {
                out.put("/memory/" + e.relativePath, readText(e.relativePath));
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    /** Persists files modified inside the V8 sandbox back onto app-private disk. */
    public synchronized void syncTextFilesFromSandbox(
            Map<String, String> vfsFiles, @Nullable Set<String> deletedPaths) {
        ensureLayout();
        for (Map.Entry<String, String> entry : vfsFiles.entrySet()) {
            try {
                writeText(entry.getKey(), entry.getValue());
            } catch (IOException | SecurityException ignored) {
            }
        }
        if (deletedPaths != null) {
            for (String del : deletedPaths) {
                if (del.startsWith("/memory/scratch/")) continue;
                try {
                    deleteFile(del);
                } catch (IOException | SecurityException ignored) {
                }
            }
        }
    }

    /** Exports the entire memory directory as a standard ZIP archive. */
    public synchronized int exportZip(OutputStream out) throws IOException {
        ensureLayout();
        List<MemoryEntry> entries = listFiles(/* includeScratch= */ true);
        int count = 0;
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            for (MemoryEntry e : entries) {
                File f = resolveSafe(e.relativePath);
                if (!f.isFile()) continue;
                zos.putNextEntry(new ZipEntry("memory/" + e.relativePath));
                try (FileInputStream fis = new FileInputStream(f)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = fis.read(buf)) > 0) {
                        zos.write(buf, 0, n);
                    }
                }
                zos.closeEntry();
                count++;
            }
        }
        return count;
    }

    private static byte[] readBytesRaw(File f) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static void writeBytesRaw(File f, byte[] data) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        }
    }
}
