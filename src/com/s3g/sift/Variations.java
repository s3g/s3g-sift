package com.s3g.sift;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.*;

/** Subsequence DTW on the spectral peaks inside the example. Step limits bound local stretch. */
final class Variations {
    static final class Warp {
        final int[] source, target;
        Warp(int[] source, int[] target) {
            this.source = source;
            this.target = target;
        }
        int at(int sample) {
            return map(source, target, sample);
        }
        int inverse(int sample) {
            return map(target, source, sample);
        }
        private static int map(int[] a, int[] b, int x) {
            if (x <= a[0])
                return b[0];
            if (x >= a[a.length - 1])
                return b[b.length - 1];
            int i = Arrays.binarySearch(a, x);
            if (i >= 0)
                return b[i];
            i = -i - 2;
            return b[i] + (int) Math.round((x - a[i]) * (double) (b[i + 1] - b[i]) / (a[i + 1] - a[i]));
        }
    }
    static List<Occurrences.Item> find(
        File index, int samples, int size, int from, int to, SpectralRegion shape) throws IOException {
        int hop = size / 2, bins = hop + 1, span = (to - from - 1) / hop;
        if (span < 3)
            return Occurrences.find(index, samples, size, from, to, shape);
        int step = Math.max(1, (span + 39) / 40), rows = 1 + span / step;
        int frames = (samples + hop - 1) / hop, cols = 1 + (frames - 1) / step;
        int stride = step * hop, phase = from % hop;
        // Leave the trailing partial hop to the final anchor.
        int tail = to - (from + (rows - 1) * stride);
        try (RandomAccessFile in = new RandomAccessFile(index, "r")) {
            if (in.length() != (long) frames * bins)
                throw new IOException("Incomplete search index");
            ByteBuffer data = in.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, in.length());
            byte[][] path = new byte[rows][cols];
            double[] two = new double[cols], prev = new double[cols], cur = new double[cols],
                     previousCost = new double[cols];
            Arrays.fill(two, Double.POSITIVE_INFINITY);
            boolean energy = false;
            for (int i = 0; i < rows; i++) {
                int point = from + i * stride;
                Occurrences.Template slice =
                    new Occurrences.Template(data, point, point + 1, shape, hop, bins, frames, true);
                energy |= slice.used > 0;
                for (int j = 0; j < cols; j++) {
                    double cost = slice.used == 0 ? .18 : 1 - slice.score(data, j * step, bins);
                    if (i == 0)
                        cur[j] = cost;
                    else {
                        double best = j > 0 ? prev[j - 1] : Double.POSITIVE_INFINITY;
                        byte dir = 1;
                        if (j > 1 && prev[j - 2] + .085 < best) {
                            best = prev[j - 2] + .085;
                            dir = 2;
                        }
                        if (i > 1 && j > 0 && two[j - 1] + previousCost[j] + .085 < best) {
                            best = two[j - 1] + previousCost[j] + .085;
                            dir = 3;
                        }
                        cur[j] = best + cost;
                        path[i][j] = dir;
                    }
                    previousCost[j] = cost;
                }
                double[] tmp = two;
                two = prev;
                prev = cur;
                cur = tmp;
            }
            if (!energy)
                throw new IOException("The example contains too little sound to match");
            List<Integer> ends = new ArrayList<>();
            for (int j = 1; j < cols; j++)
                if (prev[j] / rows < .34 && prev[j] <= prev[j - 1]
                    && (j + 1 == cols || prev[j] < prev[j + 1]))
                    ends.add(j);
            final double[] distance = prev;
            ends.sort((a, b) -> Double.compare(distance[a], distance[b]));
            TreeMap<Integer, Occurrences.Item> hits = new TreeMap<>();
            hits.put(from, new Occurrences.Item(from, to, shape, true));
            for (int endCol : ends) {
                int i = rows - 1, j = endCol;
                int[] x = new int[rows + 1], y = new int[rows + 1];
                for (int r = 0; r < rows; r++)
                    x[r] = from + r * stride;
                while (i > 0) {
                    y[i] = j * stride + phase;
                    int dir = path[i][j];
                    if (dir == 3) {
                        y[i - 1] = y[i] - stride / 2;
                        i -= 2;
                        j--;
                    } else {
                        i--;
                        j -= dir == 1 ? 1 : 2;
                    }
                }
                y[0] = j * stride + phase;
                x[rows] = to;
                y[rows] = Math.min(samples, y[rows - 1] + tail);
                int a = y[0], b = y[rows];
                if (b <= y[rows - 1] || b - a < (to - from) * .55 || b - a > (to - from) * 1.8)
                    continue;
                Map.Entry<Integer, Occurrences.Item> before = hits.floorEntry(a),
                                                     after = hits.ceilingEntry(a);
                if (before != null && before.getValue().end > a || after != null && b > after.getKey())
                    continue;
                hits.put(a, new Occurrences.Item(a, b, shape, false, new Warp(x, y)));
            }
            return new ArrayList<>(hits.values());
        }
    }
}
