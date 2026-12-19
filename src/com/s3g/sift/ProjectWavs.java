package com.s3g.sift;

import android.net.Uri;
import java.io.*;
import java.util.*;
import java.util.regex.*;

final class ProjectWavs {
    static String name(String value) throws IOException {
        String s = value.trim();
        if (s.isEmpty() || s.length() > 64 || s.startsWith(".") || s.endsWith(".")
            || s.matches(".*[\\\\/:*?\"<>|\\p{Cntrl}].*"))
            throw new IOException("Use 1–64 characters without path or control characters");
        return s;
    }
    private static String fileName(String prefix, int n) {
        return String.format(Locale.US, "%s-%03d.wav", prefix, n);
    }
    private static int next(Collection<String> names, String prefix) {
        Pattern pattern = Pattern.compile(Pattern.quote(prefix) + "-(\\d+)\\.wav", Pattern.CASE_INSENSITIVE);
        int next = 1;
        for (String name : names) {
            Matcher m = pattern.matcher(name);
            if (m.matches()) {
                try {
                    long id = Long.parseLong(m.group(1));
                    if (id < Integer.MAX_VALUE - 1)
                        next = Math.max(next, (int) id + 1);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return next;
    }
    static void export(SiftFolder library, File source, int size, List<Occurrences.Item> items,
        String project, String prefix) throws IOException {
        export(library,source,size,items,project,prefix,StereoLens.OFF);
    }
    static void export(SiftFolder library, File source, int size, List<Occurrences.Item> items,
        String project, String prefix, StereoLens lens) throws IOException {
        export(library, source, size, items, project, prefix, lens, Wave.RATE);
    }
    static void export(SiftFolder library, File source, int size, List<Occurrences.Item> items,
        String project, String prefix, StereoLens lens, int rate) throws IOException {
        if (items.isEmpty()) throw new IOException("Select at least one item");
        Uri dir = library.directory(library.directory(library.root, "Projects"), name(project));
        prefix = name(prefix);
        List<String> names = new ArrayList<>();
        for (SiftFolder.Entry f : library.children(dir, "")) names.add(f.path);
        int next = next(names, prefix);
        List<Uri> created = new ArrayList<>();
        try {
            for (Occurrences.Item item : items) {
                Peel mix = lens.filters() ? new Peel(Collections.singletonList(item),lens,0,-60) : null;
                created.add(library.stage(dir,
                    out
                    -> Wave.exportAtRate(source, item.start, item.end, item.outline(), size, out,
                        p -> {}, mix == null ? null : new Peel.Live(mix), rate)));
            }
            for (int i = 0; i < created.size(); i++)
                created.set(i, library.publish(created.get(i), fileName(prefix, next++)));
        } catch (IOException | RuntimeException fail) {
            for (Uri uri : created) library.discard(uri);
            throw fail;
        }
    }
}
