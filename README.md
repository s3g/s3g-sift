# s3g SIFT for AYN Thor

SIFT is a field recorder and sample instrument. Record the built-in microphone, mark examples by ear, and audition two estimated layers and the remaining sound. The original and every layer share the same timeline. Analysis runs on the handheld.

## First take

1. Tap **Record** or press **Start**. Allow microphone access when Android asks. For two seconds of optional pre-roll, tap **Arm** first, then **Record** when you hear something. **Disarm** discards the rolling buffer.
2. Hold **L1 / Learn A** during a sound you want to follow. For crickets under a passing aircraft, mark a few exposed chirps before the flyover. Hold **R1 / Learn B** over a section where the aircraft is prominent. Each new mark replaces the previous example for that slot.
3. Press **Start / Save**. SIFT closes the original WAV and analyzes it in the background. With no marks, it chooses a short representative example and a contrasting passage. You can record another take while it works.
4. On **Select**, choose **Time** for a full-frequency excerpt, **Box** to drag opposite corners around a band, or **Lasso** to trace a freehand area on the upper spectrogram. Lift to close the lasso. **Brush** paints a stroke, and **Wand** selects connected sound from a tap. **Partial** follows a tonal ridge as its pitch changes. Drawing a spectral selection returns you to Source.
5. Spread or pinch two fingers on the upper screen to zoom time and frequency together. Slide both fingers to pan. On the lower screen, **Zoom + / −** changes magnification, **Fit Selection** fits the current outline, and **Full View** returns to the whole spectrogram. Zoomed detail is calculated from the original WAV. Your selection stays anchored to the same sound.
6. Press **Play** to hear the selection. On **Sift**, choose **Learn A** or **Learn B** to train that layer from the original inside the outline. Tap **Whole** on Select, choose **A** or **B** on Sift, then **Play** to hear what the example picked up across the take. The two colored example outlines reopen with the recording.
7. Use **‹ Frag / Frag ›** to select detected regions. With a time selection, **Similar** auditions other fragments ranked by resemblance to that excerpt. Press again to hear the next match.
8. **Export WAV** writes the selected layer into the linked project folder. **Save as…** opens the Android file picker for a different destination. With a box or lasso active, it exports the enclosed spectrum over the selected interval. Choose **Whole** to export a complete, time-aligned stem. **Takes** reopens previous recordings.

The spectrogram fills the upper display. The lower display has six fixed pages: **Takes**, **Select**, **Edit**, **Sift**, **Export**, and **Setup**. Take and match lists have previous and next pages. The LCD shows elapsed time and level. The scrub bar and **Play**, **Pause**, **Stop**, **Arm**, and **Record / Save** stay at the bottom on every page. Pause holds the playhead. Stop returns to the selection start or the beginning of the take. Drag the bar to seek. Scrubbing outside a selection releases it. The D-pad moves focus and **A** activates the focused control. A single-display layout places the spectrum and controls side by side.

Open **Setup → About** for the installed version, audio APIs, SIFT’s on-device Java analysis and processing methods, and the IBM Plex Mono typeface credit.

## Browse and manage takes

**Takes → Browse** opens the library on the upper screen. Choose **Sources** for recordings and imports, or **Canvases** for independent extracts and renders made with older versions. Search by name or process. Select a row to see its duration and channel count. **Audition** previews the current edit at unity. **Open** loads it in the editor.

**Rename** gives a take a display name. **Archive** hides it from the Takes page and the active library. An open take can stay in the editor while archived. Choose **Archived → Restore** to bring it back with its audio, edits and partial tracks.

## Open a WAV

On the Thor, use **Takes → Open WAV** and choose a file in Android Files. SIFT imports it as a new take and opens its spectrogram on **Select**.

From a Mac, connect the Thor over USB with USB debugging enabled and the Mac authorized. Double-click [open-wav-on-thor.command](scripts/open-wav-on-thor.command) in Finder and choose a WAV. The helper uses Android platform-tools (`adb`), keeps a device copy under `Download/SIFT/`, and opens the recording in SIFT. You can also run `scripts/open-wav-on-thor.command "/path/to/take.wav"` from Terminal.

For stereo field recordings, choose **Linked stereo**, the first import option. SIFT keeps left and right together through playback, spectral and time edits, clipboard, canvases, processing, and stem or group WAV export. The upper screen shows the combined spectral energy of both channels. One outline and one learned mask act on both channels, including material that cancels when summed to mono. Lower-screen **STEREO** identifies a linked take. The working format is 48 kHz, 16-bit PCM.

**Left**, **Right**, **Mid** (the average), and **Side** (half the difference) remain available for making a mono study. To get linked stereo for a previously imported mono take, reopen the original two-channel file. A mono clipboard pasted into stereo goes to both channels. Pasting a stereo clipboard into a mono take creates a stereo edit revision.

The importer accepts RIFF WAV with one or two channels, 8–192 kHz, up to 15 minutes. Supported encodings are 8-, 16-, 24-, and 32-bit integer PCM and 32-bit float. Four-channel H2n recordings require a mono or stereo render before import.

## Brush and Wand

On **Select**, choose **Brush** or **Wand**, then **Params**. Brush starts in **Add** mode with a 16 dp radius. Paint several strokes to include separate sounds, or use **Subtract** to carve holes. The optional level gate limits strokes to bins above the amplitude floor.

Wand starts in **New** mode with **Level · Auto**. Tap near a sound. **Tap reach** (14 dp by default) controls how far Wand can look for a starting cell on the screen. Set it to zero for an exact tap. Auto favors strong nearby cells and grows a connected selection down to **Spread** dB below the starting level. The default spread is 12 dB. Reduce it for a tighter outline or increase it to follow quieter tails. Auto can pick up signals down to −90 dBFS. **Level · Fixed** uses an absolute floor (initially −48 dBFS) and picks the nearest cell within reach that meets it. The LCD reports the starting level and floor after a pick. A fixed-level miss reports the nearby peak so you can set the floor by ear and level. Both modes respect the visible time and frequency range and your Low/High frequency limits. The resulting selection can be auditioned, learned, matched, edited, extracted, or exported.

## Track a tonal partial

Choose **Select → Partial**, then tap a narrow line in the upper spectrogram. Try one harmonic of a passing engine, a whistle, or a sustained insect tone. A mint line shows the estimated pitch. The tracker follows the ridge forward and backward within the visible time and frequency range. Zoom first to work on one phrase. Where tones cross or disappear into noise, check the line by eye and ear. This workflow draws on [SPEAR’s sinusoidal partial editor](https://www.klingbeil.com/spear/).

**Tracks → Add / remove** lets you tap more harmonics or tap a selected line to drop it. **Replace** starts a fresh selection on the next tap. **Play** auditions the original audio through a narrow spectral mask around the lines. You can use that selection with Learn, Find All, Edit, or Transpose.

- **Keep tones** replaces the selected interval with synthesized sinusoids. Stereo shares the pitch trajectory and measures level and phase independently in each channel.
- **Keep residue** subtracts those sinusoids from the same interval. The tones and residue from the same revision sum at unity to the source excerpt.
- **Foreground** keeps the tracked tones at unity and lowers the surrounding sound. Open **Bed** and use the slider or enter a level from −24 to 0 dB. The default is −12 dB. At 0 dB the mix reproduces the original excerpt.
- To compare treatments, apply one, tap **Edit → Undo**, then use **Select → Partial → Tracks → Recall tracks**. New treatments enter the same working take. For a separate library item, use **Edit → New canvas** on the result.

## Stereo lens, spectral peel and harmonic families

**Select → Stereo lens** or **Sift → Stereo lens** opens the color and range controls on a linked stereo take. **Balance** runs from cyan on the left to pink on the right, with equal channel power at center. **Coherence** runs from slate to lime and measures local agreement in five neighboring FFT bins. Polarity-inverted copies can be highly coherent. The min and max controls dim cells outside the range. **Level** restores the ordinary spectrum.

Draw a time range, box or lasso. On Source, the active range filters selection audition and WAV export. **Focus selection** turns the audible cells inside the outline and range into a regular editable FFT-cell selection. **Find all** continues to score occurrences by sound. The lens filters the bins within those occurrences, so an occurrence on the opposite side can yield a quiet or silent clip.

After **Sift → Find all**, tap **Spectral peel** and press **Play** to hear the whole timeline. Move **Matches** and **Remainder** independently from mute to unity. Move **Similarity** as the take plays, or open **Stereo lens** and use **Back** to return to the running mix. The seed and checked matches contribute to Matches. All other energy feeds Remainder. With both gains at 0 dB the two components reconstruct the source. **Apply mix** creates one undoable edit in the working take. Use **Edit → Save work** or **Export → Whole take → Export WAV** for the mix.

For a machine with a pitched fundamental, choose **Select → Partial → Tracks → Family**, go **Back**, and tap its lowest visible ridge. SIFT follows the measured fundamental through the visible time range and looks for peaks near its integer multiples through the 16th harmonic. In **Tracks**, adjust the tolerance in cents to refit the family. Existing partial audition, foreground, residue, selection export and recall work with the resulting tracks.

## Find and export a group

1. Select one occurrence, then open **Sift → Find All**. SIFT shows the example in white and estimated recurrences in amber across the take. With Time, Box or Lasso active, tap an amber item, then Play to audition it.
2. Move **Similarity** on the Sift page to adjust the minimum score (40–100%, starting at 64%). The amber overlay updates from the cached search. The white example stays in the group. Open **Review** to include or exclude individual items. The example starts checked. The search compares spectral peaks along the example at its original frequencies and duration. Pitch-shifted, stretched, or heavily masked recurrences can be missed. On older takes the first search builds an index.
3. On **Export**, choose Source, A, B, or Rest, tap **Export Group**, enter the **Project folder** and **Item group prefix**, then **Export**. For project `Meadow` and prefix `Cricket`, SIFT writes `Documents/s3g SIFT/Projects/Meadow/Cricket-001.wav`, `Cricket-002.wav`, and so on in time order. Another export with the same project and prefix continues the numbering. Spectral items export only the material inside each matched outline. Time selections export full-band clips. Project WAVs are visible to Android’s Files app. [Android shared documents](https://developer.android.com/training/data-storage/shared/documents-files)

## Separate events from ambience

Open **Sift → Separate** on the lower screen. Set **Ambience** (1–30 seconds) and **Sensitivity** (0–100), then tap **Events** or **Bed** to render the split and listen. **Original**, **Events**, and **Bed** switch at the playhead. The first render starts with six seconds and sensitivity 50. After moving a slider, tap Events or Bed to apply the change. A longer ambience window can retain longer events, and higher sensitivity sends quieter spectral changes into Events.

The upper spectrum marks event energy in amber and shows detected time ranges along the bottom. Tap a range with the Time tool to select it for playback. **Review events** lets you include or exclude ranges. **Export events** writes the checked excerpts from the Events stem, even while listening to Bed. **Export bed** writes the whole aligned Bed. Both use **Documents/s3g SIFT/Projects/Project/Prefix-001.wav** numbering. For a full-length Events WAV, choose **Export → Events → Whole take → Export WAV**.

The separator estimates a rolling 30th-percentile background level for each FFT bin, then uses the local level excess to form a soft event mask. Both stereo channels use that mask and retain their own phase. Events and Bed sum back to the working recording sample for sample. The split reopens with its edit revision. A steady chorus and a sustained machine can share a bed. Use Learn A/B when you have examples of the particular sources you want.

## Learn an environmental sound

- **Find All → Review → Learn group A/B** uses the checked occurrences, including the example if checked. Keep at least two. SIFT measures corresponding points in each accepted outline, takes a median across repetitions and fits the recurring spectra across the whole take. For insects under an aircraft, start with exposed chirps at different distances from the flyover. A sound present in every example can also enter the learned layer. Listen to the layer and **Rest**. [User-guided repetition extraction](https://users.cs.northwestern.edu/~zra446/repet.html)
- **Evolve A** and **Evolve B** learn several spectral templates from one changing example using seeded nonnegative matrix factorization (NMF). Draw around the rise and fall of an engine or a call with several pitches. SIFT fits a varying combination of the templates to each frame. Ordinary **Learn A/B** replaces that slot with its original profile method. Learned dictionaries reopen with the take and carry through edits and FFT changes. [Seeded NMF overview](https://learn.flucoma.org/reference/bufnmf/)
- **Variations** runs subsequence dynamic time warping on the spectral peaks inside a selection. The amber outlines follow local differences in timing, and group export uses each occurrence’s own duration. The search follows the example’s frequencies. Very short examples use **Find All** matching. [Subsequence DTW](https://www.audiolabs-erlangen.de/resources/MIR/FMP/C7/C7S2_SubsequenceDTW.html)
- On **Select**, tap **Fragments** to switch to **Scenes**. The arrows step through coarse changes in spectral texture and select each scene for playback or export. Tap **Scenes** to return to individual fragments. A uniform recording can have a single scene. [Novelty-based segmentation](https://www.audiolabs-erlangen.de/resources/MIR/FMP/C4/C4S4_NoveltySegmentation.html)

These algorithms use SIFT’s own Java FFT, spectral index, masks, and overlap-add renderer. The published methods above are references for the algorithms.

## Edit a recording

Choose **Source**, make a selection, and tap **Edit**. **Copy** places the selected sound on the clipboard. With **Time**, **Cut** closes the gap, **Erase** silences the range, and **Paste** inserts at the playhead. With **Box** or **Lasso**, **Cut** and **Erase** subtract the enclosed spectral material while preserving the timeline. A spectral **Paste** mixes the clipboard at its original frequencies. Tap the spectrogram or scrub to place the playhead before pasting. A mix reaching full scale clips at the 16-bit limit.

Audio edits and effects enter the same working take. The Edit LCD shows **Draft** or **Saved** and your position in its revision history. Use **Undo** and **Redo** to audition earlier and later edits. Applying a new edit after Undo starts a new branch and replaces the redo steps. The last saved audio remains available through **Save work → Revert…**. SIFT reopens the draft and its history when you return to the take.

**Edit → Save work** sets the current audio as the saved version. **Keep undo and redo history** is the default. **Remove intermediate edit files** keeps the saved audio and original recording, discards intermediate revisions and clears undo and redo. **Revert…** lets you bring the last save or original recording into the editor as an undoable change. **Export WAV** writes an independent file. **New canvas** copies a selection to a separate library item.

## Process a sound

On **Edit** or **Sift**, choose a layer and tap **Process**. The upper-screen window shows the layer, selection type and duration. Pick an effect, move a slider or tap its number to type an exact value, then choose **Apply to take**. The resulting interval is selected for playback. **Cancel render** on Edit or Sift discards an unfinished render.

A spectral selection replaces the sound inside the mask and mixes the result back with the surrounding audio. Processing a learned layer also preserves the other layers in the source mix. Sample peaks above the 16-bit range clip. **Select → Whole** processes the whole active layer.

- **Resynth** takes the strongest 1–64 local peaks and their neighboring bins from each spectral frame. Lower settings emphasize pitched components.
- **Convolve** uses the beginning of the input as its impulse. Set **Impulse** from 1 to 2000 ms, or use **Edit → Copy** on a second sound and select **Use clipboard impulse**. Its decay mixes with the following audio and extends the take when necessary.
- **Expand** stretches the selection by an integer factor from 1× to 8×. Following audio moves later. Sustained pitches keep their frequency, while percussive attacks can spread across time.
- **Transpose** shifts the selection from −24 to +24 semitones at the same duration. Linked stereo shares a phase correction and resampling clock.
- **Accumulate** sustains spectral energy until a louder sound takes over in that band. **Half-life** sets how long held bands take to fall by half in amplitude, from 50 to 3000 ms. **Tail** adds 0–30000 ms of ring-out after the selection. It defaults to 2000 ms. The tail plays over subsequent audio and extends the take only for the portion past its end. Set it to 0 for a length-preserving edit. [CDP FOCUS ACCU](https://www.composersdesktop.com/docs/html/cfocus.htm)

## FFT resolution

In **Setup**, FFT size sets the analysis window. At 48 kHz, **2,048** gives 23.4 Hz bin spacing over a 43 ms window, **4,096** gives 11.7 Hz over 85 ms, and **8,192** gives 5.9 Hz over 171 ms. A longer window helps trace close, steady pitches and spreads short transients across more time. The FFT size is saved with the take and used by the spectrum, masked audition and editing, Find All, Learn A/B, and masked WAV export. New takes use the most recently chosen size.

The **Overlap** buttons set how far the display advances between measurements. At 8,192 points, **50%** gives a new column every 85.3 ms, **75%** every 42.7 ms, and **87.5%** every 21.3 ms. The default is **87.5%**. Select a lower overlap for faster redraws on long takes. The upper screen starts with the saved overview. On the THOR, wgpu then maps the linked-channel FFT magnitudes to the physical plot pixels through Vulkan. Zoom reuses cached time tiles with all native frequency bins. Wide views preserve local peaks, and close views interpolate between measured bins and hops. The Canvas path handles unavailable Vulkan surfaces. Setup shows bin spacing and time per step. Overlap is a display preference shared across takes. The selection tools' stored cell grid, audio rendering, and matching use a half-window hop.

## Audio and storage

Open **Setup → Library folder** once. In Android Files choose **Documents/s3g SIFT** and tap **Use this folder**. Choosing **Documents** also works and SIFT creates its own subfolder. SIFT remembers the folder after restarting. Linking gathers earlier recordings, saved edits and accessible WAV exports from **Music/SIFT**. Earlier files remain available at their original locations.

- **Recordings/** holds captured takes, imported audio and new canvases as ordinary WAVs. Audio opened from the shared library already has a public source.
- **Saved/** holds WAV snapshots of explicitly saved edits, grouped by take. Repeated saves of the same revision use one snapshot.
- **Projects/<project>/** holds single WAV, event, bed and group exports with the chosen numbered prefix. Existing names continue the sequence.
- **Takes → Browse → Folder WAVs** lists WAVs recursively anywhere under **s3g SIFT**, including files copied there over USB. Search by filename or folder, audition an item or open it for editing. Reopening the browser refreshes the listing. **All** also includes the shared WAVs.

SIFT keeps its editable take state, undo history, selection data, and analysis files in private storage. Recording can continue before the library is linked. Link or reselect the folder to gather outstanding audio.

Capture is foreground-only, in 48 kHz mono 16-bit PCM. Leaving the app finalizes the current take, and a take automatically closes at 15 minutes. **Input Mic** uses Android’s standard microphone capture path. Tap it before recording to select **Input Raw** if you prefer unprocessed capture on supported devices. SIFT checks that the built-in microphone is the active input.

**Listen Auto** measures the original take and raises quiet playback toward −24 dBFS RMS, allowing 9 dB of peak headroom and up to 42 dB of gain. All layers and fragments use the same gain. Tap the button for **Listen Unity** to hear the recorded levels. The meter shows input peak during recording, source peak and RMS after saving, and the active output and playback peak while listening. Exported WAVs retain their recorded or rendered levels.

The separator learns spectral profiles from two examples. For a box or lasso it measures only the enclosed time-frequency bins, retaining local spectra along the trace so a moving sound can match at different points in its trajectory. An ordinary time mark for B can include the underlying A sound, which SIFT estimates before fitting both examples. Unassigned energy goes to **Rest**. Each of the three aligned PCM layers can be exported separately. Summing them at unity reconstructs the original samples. Overlapping sources with similar spectra can bleed across layers. A, B and Rest are listening estimates the performer can refine. The sound names in the example are supplied by the listener.

Automatic fragments come from spectral changes. Similarity uses spectral shape and variation in level within frequency bands. All processing in this version is local Java DSP.

## Mount the library in Mac Finder over USB

1. Connect the THOR with a data-capable USB cable. Enable Android USB debugging and authorize your Mac. The Mac helper uses the free Android SDK Platform-Tools (`adb`).
2. In SIFT open **Setup → Share over USB**. For a fresh installation, first link **Documents/s3g SIFT** using **Library folder**.
3. Double-click **[Mount SIFT.command](scripts/Mount%20SIFT.command)** on the Mac. Finder opens the mounted **s3g SIFT** volume at `~/Volumes/s3g SIFT`. Open **Projects** for event exports, or drag a WAV into a project and reopen **Takes → Browse → Folder WAVs** on the THOR.
4. Eject the volume in Finder before unplugging the cable, then tap **Stop USB share**. The USB listener stays available when you switch apps while Android keeps SIFT alive. If Android closes SIFT or the cable disconnects, reopen SIFT, enable USB sharing and run the helper again. The helper checks that the mounted library responds to a directory listing before reopening Finder. After ejecting, the helper releases its own ADB forward. To reconnect, run the helper again while sharing is enabled.

The share resolves files through the linked Android Documents folder. It accepts the Android USB debugging daemon on a local socket and uses macOS’s built-in WebDAV filesystem. [Android local sockets](https://developer.android.com/reference/android/net/LocalServerSocket) · [WebDAV specification](https://www.rfc-editor.org/rfc/rfc4918.html)

## Share files over Wi-Fi

On the THOR, choose **Setup → Share over Wi-Fi**. Link **Documents/s3g SIFT** when prompted. On a computer connected to the same local network, open the displayed HTTP address in a browser and enter the eight-digit pairing code. The browser lists files recursively under the linked SIFT folder, including recordings, project exports and edits saved there. Downloads use the individual filename. Uploads arrive in **Documents/s3g SIFT/Imports**. An existing name gets a numbered suffix. Transferred WAVs appear in **Takes → Browse → Folder WAVs**.

**Done** closes the address card. **Setup → Wi-Fi details** shows it again or lets you **Stop sharing**. Leaving SIFT stops the Wi-Fi listener and invalidates that session’s code. USB Finder mounting remains available through its own Setup control.

## Build and verify

From this directory, run `bash build-apk.sh` with JDK 17, Android Platform 34 and Android Build Tools 34.0.0 installed. The arm64 renderer also requires the Android NDK (default 30.0.16248370, or set ANDROID_NDK_HOME), Python 3, and a one-time download of the SHA-256-pinned [wgpu-native v29.0.1.1 Android release](https://github.com/gfx-rs/wgpu-native/releases/tag/v29.0.1.1). The script creates `build/s3g-sift.apk` and a local signing identity under `.debug/`. Keep the signing key for future in-place updates. The Android package is `com.s3g.sift`.

Run the portable audio checks with a JDK on your path.

```sh
mkdir -p build/test
javac --release 8 -d build/test src/com/s3g/sift/{Wave,Spectrum,SpectralRegion,SpectralCells,SpectralPaint,SpectrumViewRange,SpectrumTiles,StereoLens,Peel,Analysis,Takes,Occurrences,TakeEditor,Transforms,SincKernel,WavImport,Learned,Variations,Partials,EventBed}.java tests/*.java
java -cp build/test com.s3g.sift.LensPeelTest
java -cp build/test com.s3g.sift.EventBedTest
java -cp build/test com.s3g.sift.SeparationTest
java -cp build/test com.s3g.sift.EditorTest
java -cp build/test com.s3g.sift.PaintTest
java -cp build/test com.s3g.sift.TransformTest
java -cp build/test com.s3g.sift.WavImportTest
java -cp build/test com.s3g.sift.LinkedAnalysisTest
java -cp build/test com.s3g.sift.PartialTest
```

The tests exercise environmental mixtures, sample-exact reconstruction, brush and wand masks, related-fragment ranking, selection export, take recovery and compatibility, two-axis zoom and pan, all nine combinations of FFT size and display overlap, and the resulting visual detail on a chirp.

For dual-screen hardware checks, build and install the separate test app with `bash build-apk.sh --navigation-test` and `adb install -r build/sift-navigation-test.apk`. Run `adb shell am instrument -w com.s3g.sift.navigationtest/com.s3g.sift.NavigationCheck`. It uses synthetic recordings in the test app’s own storage.

## License

SIFT source code is distributed under the [BSD 3-Clause License](LICENSE). IBM Plex Mono is distributed with its license in `assets/fonts/OFL.txt`.

The focused Vulkan hardware check uses the same test package. Run `adb shell am instrument -w -e gpu true com.s3g.sift.navigationtest/com.s3g.sift.NavigationCheck` on a connected dual-screen THOR.

For stereo lens, spectral peel and harmonic-family controls, use the same instrumentation with `-e lens true`. Run `python3 tests/WifiTransferTest.py` for a browser-protocol round trip from the Mac using the isolated test library. On an isolated WLAN, `--on-thor` exercises the same Wi-Fi-bound endpoint using a client on the handheld.
