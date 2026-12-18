package com.s3g.sift;

/** Windowed-sinc fractional-delay filters shared by import and pitch transposition. */
final class SincKernel {
    static final int PHASES = 256;
    final int radius, taps;
    final double[][] weights;

    SincKernel(double sourceFramesPerOutput) {
        double bandwidth = Math.min(1, 1 / sourceFramesPerOutput);
        radius = (int) Math.ceil(24 / bandwidth);
        taps = 2 * radius + 1;
        double cutoff = .96 * bandwidth;
        weights = new double[PHASES][taps];
        for (int p = 0; p < PHASES; p++) {
            double sum = 0;
            for (int j = 0; j < taps; j++) {
                double x = j - radius - p / (double) PHASES;
                double window = Math.abs(x) > radius
                    ? 0
                    : .42 + .5 * Math.cos(Math.PI * x / radius) + .08 * Math.cos(2 * Math.PI * x / radius);
                weights[p][j] = window * (x == 0 ? cutoff : Math.sin(Math.PI * cutoff * x) / (Math.PI * x));
                sum += weights[p][j];
            }
            for (int j = 0; j < taps; j++)
                weights[p][j] /= sum;
        }
    }
}
