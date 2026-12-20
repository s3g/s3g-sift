package com.s3g.sift;

import static com.s3g.sift.Controls.Page.*;

/** Destinations within each console page. Names are also used to restore activity state. */
enum TaskGroup {
    MARK(SELECT, "Mark", "Draw or pick a sound on the spectrum."),
    REFINE(SELECT, "Refine", "Adjust the active tool or clear the selection."),
    VIEW(SELECT, "View", "Zoom the spectrum or step between fragments."),
    CUT(EDIT, "Cut & place", "Move a selection in time and frequency."),
    SHAPE(EDIT, "Shape", "Adjust spectral level, edges and fades."),
    PROCESS(EDIT, "Process", "Transform the selected sound or whole take."),
    REPEATS(SIFT, "Find repeats", "Select an example to find other occurrences."),
    LEARN(SIFT, "Learn A / B", "Learn from an example, then audition the layers."),
    EVENTS(SIFT, "Events / bed", "Separate short events from the background."),
    CLIPS(ARRANGE, "Clips", "Lift a selection out of the bed or duplicate it."),
    PLACEMENT(ARRANGE, "Placement", "Set a clip’s start, pitch, gain and edges."),
    GROUPS(ARRANGE, "Groups", "Adjust related clips and audition the mix."),
    SINGLE(EXPORT, "One WAV", "Write the selected sound or the whole take."),
    BATCH(EXPORT, "Batch", "Write one numbered WAV for each checked item."),
    MIX(EXPORT, "Mix", "Write the full arrangement to a stereo or mono WAV."),
    AUDIO(SETUP, "Audio", "Choose the input mode and monitoring level."),
    SPECTRUM(SETUP, "Spectrum", "Set FFT resolution and display overlap."),
    FILES(SETUP, "Files", "Choose a library or share files with another device.");

    final Controls.Page page;
    final String label, purpose;
    TaskGroup(Controls.Page page, String label, String purpose) {
        this.page = page;
        this.label = label;
        this.purpose = purpose;
    }
}
