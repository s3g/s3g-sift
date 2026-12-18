package com.s3g.sift;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import java.io.*;
import java.util.*;
import static android.provider.DocumentsContract.Document.*;

final class SiftFolder {
    static final String NAME = "s3g SIFT";
    static final String PATH = "Documents/" + NAME;
    static final int CHOOSE = 26;
    final File cacheDir;
    final ContentResolver resolver;
    final Uri tree, root;
    private final SharedPreferences receipts;
    final SharedPreferences usbTransactions;
    private static final String[] COLUMNS = {COLUMN_DOCUMENT_ID, COLUMN_DISPLAY_NAME, COLUMN_MIME_TYPE,
        COLUMN_SIZE, COLUMN_LAST_MODIFIED};
    interface Source { InputStream open() throws IOException; }
    interface Writer { void write(OutputStream out) throws IOException; }

    static final class Entry {
        final Uri uri;
        final String path;
        final boolean directory;
        final long size, modified;
        Entry(Uri uri, String path, boolean directory, long size, long modified) {
            this.uri = uri;
            this.path = path;
            this.directory = directory;
            this.size = size;
            this.modified = modified;
        }
        String fingerprint() { return uri + "@" + modified + "/" + size; }
    }

    SiftFolder(Context ctx, Uri tree) throws IOException {
        cacheDir = ctx.getCacheDir();
        this.tree = tree;
        resolver = ctx.getContentResolver();
        receipts = ctx.getSharedPreferences("shared-wavs", Context.MODE_PRIVATE);
        usbTransactions = ctx.getSharedPreferences("usb-transfers", Context.MODE_PRIVATE);
        Uri selected = doc(DocumentsContract.getTreeDocumentId(tree));
        String name = displayName(selected);
        if (NAME.equalsIgnoreCase(name))
            root = selected;
        else if ("Documents".equalsIgnoreCase(name))
            root = directory(selected, NAME);
        else
            throw new IOException("Choose Documents or its s3g SIFT folder");
    }
    static Uri initial() {
        File documents = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS);
        String path = new File(documents, NAME).isDirectory() ? PATH : Environment.DIRECTORY_DOCUMENTS;
        return DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:" + path);
    }
    Uri doc(String id) { return DocumentsContract.buildDocumentUriUsingTree(tree, id); }
    String displayName(Uri uri) throws IOException {
        try (Cursor c = resolver.query(uri, new String[]{COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (c == null || !c.moveToFirst()) throw new IOException("Folder or file unavailable");
            return c.getString(0);
        }
    }
    List<Entry> children(Uri dir, String prefix) throws IOException {
        Uri uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(dir));
        List<Entry> out = new ArrayList<>();
        try (Cursor c = resolver.query(uri, COLUMNS, null, null, null)) {
            if (c == null) throw new IOException("Cannot read " + prefix);
            while (c.moveToNext()) {
                String name = c.getString(1);
                if (name != null)
                    out.add(new Entry(doc(c.getString(0)), prefix + name, MIME_TYPE_DIR.equals(c.getString(2)),
                        c.isNull(3) ? -1 : c.getLong(3), c.getLong(4)));
            }
        }
        return out;
    }
    List<Entry> wavs() throws IOException {
        return files(true);
    }
    List<Entry> files(boolean audioOnly) throws IOException {
        ArrayDeque<Entry> todo = new ArrayDeque<>();
        todo.add(new Entry(root, "", true, 0, 0));
        Set<Uri> seen = new HashSet<>();
        List<Entry> wavs = new ArrayList<>();
        while (!todo.isEmpty()) {
            Entry parent = todo.removeFirst();
            if (!seen.add(parent.uri)) continue;
            for (Entry f : children(parent.uri, parent.path.isEmpty() ? "" : parent.path + "/")) {
                String name = f.path.substring(f.path.lastIndexOf('/') + 1);
                if (name.startsWith(".sift-dav-") || (!audioOnly &&
                    (name.startsWith(".") || name.matches("sift-[a-fA-F0-9-]{36}\\.part")))) continue;
                if (f.directory) todo.add(f);
                else if (!audioOnly || (!name.startsWith(".") && f.size != 0 && wav(f.path))) wavs.add(f);
            }
        }
        wavs.sort((a, b) -> a.path.compareToIgnoreCase(b.path));
        return wavs;
    }
    private static boolean wav(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".wav") || lower.endsWith(".wave");
    }
    Uri directory(Uri parent, String name) throws IOException {
        for (Entry f : children(parent, ""))
            if (name.equalsIgnoreCase(f.path)) {
                if (!f.directory) throw new IOException(name + " is a file");
                return f.uri;
            }
        Uri created = DocumentsContract.createDocument(resolver, parent, MIME_TYPE_DIR, name);
        if (created == null || !name.equals(displayName(created)))
            throw new IOException("Cannot create folder " + name);
        return created;
    }
    // The published file only becomes a WAV after the stream has closed successfully.
    Uri stage(Uri parent, Writer writer) throws IOException {
        Uri tmp = DocumentsContract.createDocument(resolver, parent, "application/octet-stream",
            "sift-" + UUID.randomUUID() + ".part");
        if (tmp == null) throw new IOException("Cannot create temporary WAV");
        try {
            try (OutputStream stream = resolver.openOutputStream(tmp, "w")) {
                if (stream == null) throw new IOException("Cannot write temporary WAV");
                try (OutputStream out = new BufferedOutputStream(stream)) { writer.write(out); }
            }
            return tmp;
        } catch (IOException | RuntimeException e) {
            discard(tmp);
            throw e;
        }
    }
    Uri publish(Uri tmp, String name) throws IOException {
        Uri uri = DocumentsContract.renameDocument(resolver, tmp, name);
        if (uri == null) throw new IOException("Cannot publish " + name);
        try {
            if (!name.equals(displayName(uri))) throw new IOException("File name already in use: " + name);
            return uri;
        } catch (IOException | RuntimeException e) {
            discard(uri);
            throw e;
        }
    }
    void discard(Uri file) {
        try { DocumentsContract.deleteDocument(resolver, file); }
        catch (IOException | RuntimeException e) { android.util.Log.w("SIFT", "Could not clean up " + file, e); }
    }
    private static void copy(Source source, OutputStream out) throws IOException {
        try (InputStream in = source.open()) {
            if (in == null) throw new IOException("Cannot read source WAV");
            byte[] block = new byte[65536];
            for (int n; (n = in.read(block)) != -1;) out.write(block, 0, n);
        }
    }
    private boolean identical(Source source, Uri existing) throws IOException {
        try (InputStream a = source.open(); InputStream b = resolver.openInputStream(existing)) {
            if (a == null || b == null) throw new IOException("Cannot compare existing WAV");
            java.security.MessageDigest hash;
            try { hash = java.security.MessageDigest.getInstance("SHA-256"); }
            catch (java.security.NoSuchAlgorithmException e) { throw new AssertionError(e); }
            byte[] buffer = new byte[65536];
            for (int n; (n = a.read(buffer)) != -1;) hash.update(buffer, 0, n);
            byte[] left = hash.digest();
            for (int n; (n = b.read(buffer)) != -1;) hash.update(buffer, 0, n);
            return Arrays.equals(left, hash.digest());
        }
    }
    // Sources are immutable captures, explicit edit checkpoints, or legacy exports.
    // A receipt also respects a subsequent user rename/removal from the shared folder.
    private void copyOnce(String key, Uri parent, String name, long length, Source source) throws IOException {
        String receipt = root + "|" + key;
        if (receipts.contains(receipt)) return;
        Map<String, Entry> names = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Entry f : children(parent, "")) names.put(f.path, f);
        String dest = name;
        for (int suffix = 2; names.containsKey(dest); suffix++) {
            Entry f = names.get(dest);
            if (!f.directory && (length < 0 || length == f.size) && identical(source, f.uri)) {
                receipts.edit().putBoolean(receipt, true).apply();
                return;
            }
            int dot = name.lastIndexOf('.');
            dest = name.substring(0, dot) + " (" + suffix + ")" + name.substring(dot);
        }
        Uri tmp = stage(parent, out -> copy(source, out));
        try { publish(tmp, dest); }
        catch (IOException | RuntimeException e) { discard(tmp); throw e; }
        receipts.edit().putBoolean(receipt, true).apply();
    }
    void shareTake(File take) throws IOException {
        File original = new File(take, "take.wav");
        if (!original.isFile()) return;
        String id = take.getName();
        if (!new File(take, "shared-source").exists() && !receipts.contains(root + "|original/" + id))
            copyOnce("original/" + id, directory(root, "Recordings"), id + ".wav", original.length(),
                () -> new FileInputStream(original));
        File saved = TakeEditor.history(take).saved;
        if (!saved.equals(take) && !receipts.contains(root + "|saved/" + id + "/" + saved.getName())) {
            File audio = new File(saved, "take.wav");
            Uri parent = directory(directory(root, "Saved"), id);
            String label = TakeEditor.label(take, saved).replaceAll("[^\\p{L}\\p{N} ._-]", "_");
            String name = label + " " + saved.getName().substring(5) + ".wav";
            copyOnce("saved/" + id + "/" + saved.getName(), parent, name, audio.length(),
                () -> new FileInputStream(audio));
        }
    }
    void migrate(File takes) throws IOException {
        directory(root, "Recordings");
        directory(root, "Projects");
        for (File take : Takes.list(takes)) shareTake(take);
        migrateMusic();
    }
    private void migrateMusic() throws IOException {
        if (Build.VERSION.SDK_INT < 29) {
            File music = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "SIFT");
            if (music.isDirectory()) copyLegacyDir(music, directory(root, "Projects"), "");
            return;
        }
        Uri media = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String base = "Music/SIFT/";
        try (Cursor c = resolver.query(media, new String[]{"_id", "relative_path", "_display_name", "_size", "date_modified"},
                 "relative_path LIKE ? AND is_pending = 0", new String[]{base + "%"}, null)) {
            if (c == null) throw new IOException("Cannot read earlier SIFT exports");
            while (c.moveToNext()) {
                String path = c.getString(1), name = c.getString(2);
                if (path == null || !path.startsWith(base) || name == null || !wav(name)) continue;
                String key = "legacy/" + path + name + "/" + c.getLong(3) + "/" + c.getLong(4);
                if (receipts.contains(root + "|" + key)) continue;
                Uri parent = directory(root, "Projects");
                for (String part : path.substring(base.length()).split("/"))
                    if (!part.isEmpty()) parent = directory(parent, part);
                Uri file = ContentUris.withAppendedId(media, c.getLong(0));
                copyOnce(key, parent, name, c.getLong(3), () -> resolver.openInputStream(file));
            }
        }
    }
    private void copyLegacyDir(File dir, Uri dest, String path) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) throw new IOException("Cannot read previous export folder " + path);
        for (File f : files) {
            if (f.isDirectory()) copyLegacyDir(f, directory(dest, f.getName()), path + f.getName() + "/");
            else if (wav(f.getName())) copyOnce("legacy/" + path + f.getName() + "/" + f.lastModified(),
                dest, f.getName(), f.length(), () -> new FileInputStream(f));
        }
    }
}
