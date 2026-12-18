package com.s3g.sift;

import java.io.*;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;

final class Takes {
    static final int[] AUTO = {-1, -1, -1, -1};

    static File next(File root) {
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.US).format(new Date());
        return new File(root, stamp + " " + UUID.randomUUID().toString().substring(0, 6));
    }
    static String title(File dir) {
        String name = dir.getName();
        int marker = name.indexOf(" import ");
        return marker < 0 ? name.substring(0, Math.min(19, name.length())) : name.substring(marker + 8);
    }
    static String canvasKind(File dir) {
        String name = dir.getName();
        if (name.contains(" import ") || !name.endsWith(" canvas"))
            return "";
        if (name.endsWith(" Tones canvas"))
            return "Tones";
        if (name.endsWith(" Residue canvas"))
            return "Residue";
        int foreground = name.lastIndexOf(" Foreground ");
        if (foreground >= 0 && name.endsWith(" dB canvas"))
            return name.substring(foreground + 1, name.length() - 7);
        int transpose = name.lastIndexOf(" Transpose ");
        if (transpose >= 0 && name.endsWith(" st canvas"))
            return name.substring(transpose + 1, name.length() - " canvas".length());
        for (Transforms.Effect effect : Transforms.Effect.values())
            if (name.endsWith(" " + effect.label + " canvas"))
                return effect.label;
        return "Canvas";
    }

    static void move(File source, File target) throws IOException {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING);
    }

    static void saveMarks(File dir, int[] refs) throws IOException {
        File tmp = new File(dir, "marks.tmp");
        try (DataOutputStream out = new DataOutputStream(new FileOutputStream(tmp))) {
            for (int v : refs)
                out.writeInt(v);
        }
        move(tmp, new File(dir, "marks"));
    }

    static int[] marks(File dir) {
        int[] values = AUTO.clone();
        try (DataInputStream in = new DataInputStream(new FileInputStream(new File(dir, "marks")))) {
            for (int i = 0; i < values.length; i++)
                values[i] = in.readInt();
        } catch (IOException unused) {
            return AUTO.clone();
        }
        return values;
    }

    static File layers(File dir) {
        try (DataInputStream in = new DataInputStream(new FileInputStream(new File(dir, "current")))) {
            String name = in.readUTF();
            if (name.matches("layers-[a-f0-9-]{36}"))
                return new File(dir, name);
        } catch (IOException unused) {
        }
        return null;
    }

    static void publish(File dir, File result) throws IOException {
        File tmp = new File(dir, "current.tmp");
        try (DataOutputStream out = new DataOutputStream(new FileOutputStream(tmp))) {
            out.writeUTF(result.getName());
        }
        move(tmp, new File(dir, "current"));
    }

    static void discardLayers(File dir) {
        if (dir == null)
            return;
        for (int i = 1; i < Analysis.FILES.length; i++)
            new File(dir, Analysis.FILES[i]).delete();
        new File(dir, "index.bin").delete();
        new File(dir, Occurrences.INDEX).delete();
        dir.delete();
    }

    static File[] list(File root) {
        File[] found =
            root.listFiles(dir -> !dir.getName().startsWith(".") && new File(dir, "take.wav").isFile());
        if (found == null)
            return new File[0];
        Arrays.sort(found, Collections.reverseOrder());
        return found;
    }

    static void recover(File root) {
        File[] dirs = root.listFiles(File::isDirectory);
        if (dirs == null)
            return;
        for (File dir : dirs) {
            if (dir.getName().matches("\\.canvas-[a-f0-9-]{36}")) {
                TakeEditor.discard(dir);
                continue;
            }
            File part = new File(dir, "capture.part"), wav = new File(dir, "take.wav");
            if (part.isFile() && !wav.exists()) {
                try {
                    Wave.repair(part);
                    move(part, wav);
                } catch (IOException ignored) {
                }
            }
            TakeEditor.prune(dir);
            EventBed.prune(dir, false);
            File[] edits = dir.listFiles(f -> f.isDirectory() && f.getName().matches("edit-[a-f0-9-]{36}"));
            if (edits != null)
                for (File edit : edits)
                    EventBed.prune(edit, false);
            File current = layers(dir);
            File[] old = dir.listFiles(f -> f.isDirectory() && f.getName().matches("layers-[a-f0-9-]{36}"));
            if (old != null)
                for (File item : old)
                    if (!item.equals(current))
                        discardLayers(item);
        }
    }
}
