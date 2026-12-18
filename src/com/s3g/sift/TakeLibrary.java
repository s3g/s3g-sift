package com.s3g.sift;

import android.content.SharedPreferences;
import java.io.File;
import java.util.ArrayList;

/** Library labels and reversible archiving use the original take directory as a stable key. */
final class TakeLibrary {
    private final File root;
    private final SharedPreferences labels;
    TakeLibrary(File root, SharedPreferences labels) {
        this.root = root;
        this.labels = labels;
    }
    File[] all() {
        return Takes.list(root);
    }
    File[] active() {
        ArrayList<File> entries = new ArrayList<>();
        for (File f : all())
            if (!archived(f))
                entries.add(f);
        return entries.toArray(new File[0]);
    }
    String name(File f) {
        return labels.getString("title/" + f.getName(), Takes.title(f));
    }
    void rename(File f, String name) {
        labels.edit().putString("title/" + f.getName(), name.trim()).apply();
    }
    boolean archived(File f) {
        return labels.getBoolean("archive/" + f.getName(), false);
    }
    void archive(File f, boolean yes) {
        SharedPreferences.Editor editor = labels.edit();
        if (yes)
            editor.putBoolean("archive/" + f.getName(), true);
        else
            editor.remove("archive/" + f.getName());
        editor.apply();
    }
    static String kind(File f) {
        String canvas = Takes.canvasKind(f);
        return !canvas.isEmpty() ? canvas : f.getName().contains(" import ") ? "Import" : "Recording";
    }
}
