# Bird Call Locator

An Android app for finding and recording birds, especially threatened species, by their calls.
It listens through the phone's microphone, recognises the species, writes everything it hears to a
field log with GPS position and a short sound clip, and helps you walk to the calling bird with
compass bearings.

- Native Android app (Kotlin, Jetpack Compose, Material 3).
- Runs on Android 8.0 or newer (minSdk 26, targetSdk 36).
- Works fully offline for core fieldwork: audio recognition, the field log, compass, triangulation
  and the offline grid plot need no internet, server or cloud service (the models are inside the
  app). When built with an optional Google Maps API key, the Locate screen can also show
  satellite, hybrid or terrain tiles online and falls back automatically to the offline plot when
  no key, Play Services or signal is available.

| Listen | Field log | Record | Species | Locate |
|---|---|---|---|---|
| ![Listen](docs/screenshots/1_listen.png) | ![Field log](docs/screenshots/2_field_log.png) | ![Record](docs/screenshots/3_record_detail.png) | ![Species](docs/screenshots/4_species.png) | ![Locate](docs/screenshots/5_locate.png) |

*Screens rendered from the app's real UI code with sample data (see "Screen renders" below).*

## What it does

### Species recognition

The app uses the **BirdNET+ V3.0 Global 10K** mobile models ("BNL" build) made by the BirdNET team
(K. Lisa Yang Center for Conservation Bioacoustics at the Cornell Lab of Ornithology, and Chemnitz
University of Technology).

- The audio model analyses 3-second windows of sound and scores **10,064 classes**: about 9,000
  bird species, plus about 420 amphibians, 330 insects, 310 mammals and 16 non-animal sound classes
  (for example gun, chainsaw, engine).
- Birds are always logged. Amphibians, insects and mammals are logged only if you switch on
  *other animals* in Settings. Non-animal sounds are logged by default.
- A **location/season model** (the "geo-model") predicts which species are expected at your GPS
  position in the current week. Detections of species that are not expected there are marked
  **Unusual here**. In Settings you can turn this off, mark unusual detections (default), or hide
  them.
- The minimum confidence for a record is set in Settings (default 50%).

### Field log

Everything heard is saved to the **Field log**, a SQLite database on the phone. Each record holds:

- species (common and scientific name) and its IUCN Red List category
- first and last time heard, number of detections, best confidence
- GPS position and its accuracy
- the geo-model's "expected here" score
- a 3-second sound clip (WAV)
- review status (unreviewed, confirmed, wrong ID) and your notes

Repeated detections of the same species less than 30 seconds apart are merged into one record, so a
bird singing for ten minutes is one row with a detection count, not hundreds of rows.

### Threatened species and threat sounds

Species in the IUCN categories **Critically Endangered (CR), Endangered (EN), Vulnerable (VU)**,
plus Extinct in the Wild (EW), are treated as threatened:

- a coloured IUCN badge in the official Red List colours, and a highlighted row in the log
- a high-priority alert notification (sound and vibration) when one is heard
- they are logged from 60% of the normal confidence threshold, flagged **Possible**, so that weak
  or distant calls are not missed (this can be switched off in Settings)

Sounds that often mean a direct threat to wildlife (gunshot, chainsaw, explosion, fire, fireworks,
sawing) are also logged and can raise an alert.

### IUCN statuses

The Red List category of each species comes from the bundled file
`app/src/main/assets/iucn_status.csv`, built by `scripts/build_iucn_status.py`. The script looks up
each scientific name in the model's species list on Wikidata (property P141, "IUCN conservation
status"), retries names not found there on iNaturalist (global IUCN status, by the iNaturalist taxon
ID in the model's labels file), and then on GBIF. It covers about 98% of the model's bird species
(8,808 of 8,984). Species without a status are shown as **NE**: either not assessed, or listed under a different
scientific name.

These are **global** Red List categories. They are not national red lists: a species' status in
your country (for example on Turkey's national red list) may be different.

To regenerate the file (for example after a model update), build the app once so the model is
downloaded, then run:

```
python3 scripts/build_iucn_status.py app/build/generated/modelAssets/model/labels.csv app/src/main/assets/iucn_status.csv
```

The script needs internet access and takes several minutes.

## Screens

- **Listen**: start/stop listening, live spectrogram, statistics for the current session and the
  list of species heard.
- **Field log**: all records, with filters (all, threatened, birds, other animals, noise & threats,
  to review) and search. Export the log as CSV or GeoJSON (for spreadsheets, QGIS, ArcGIS, Google
  Earth), or delete records.
- **Record detail**: spectrogram and playback of the clip, the facts above, review buttons
  (confirmed / wrong ID), notes, open the position in a map app, share the clip, and start locating
  the bird.
- **Species**: search all species the model knows; an **Expected here now** list for your current
  GPS position and week; a threatened-only filter; a details sheet for each species.
- **Locate**: find a calling bird by triangulation (see below).
- **Settings**: confidence threshold, threatened-species boost, unusual-species handling, which
  sound groups to log, clip saving, alerts, and how species names are shown (device language,
  English or scientific).

### Locating a bird

While the bird calls, point the top of the phone toward it and add a compass bearing. Walk some
distance sideways and add another. From two or more bearings the app estimates the bird's position
by least-squares triangulation and shows:

- the estimated position with its uncertainty, on an interactive Google Map (satellite, hybrid or
  terrain tiles) or the offline local grid plot via a one-tap `Map | Plot` toggle
- a guidance arrow with the distance to the bird and which way to turn

Audio recognition, the field log, compass, triangulation and the offline grid plot remain 100%
offline. Google Maps tiles are optional and enabled when the app is built with a Maps SDK for
Android API key (see [Optional Google Maps tiles](#optional-google-maps-tiles)); if no key, Google
Play Services or signal is available, Locate automatically falls back to the offline plot.

The compass uses the phone's rotation-vector sensor and is corrected from magnetic to true north
with Android's built-in World Magnetic Model. If the phone has no usable compass, you can type in
bearings read from a hand compass.

## Listening in the background, and privacy

- Listening runs as a foreground service: it keeps going with the screen off, and a notification
  with a **Stop** button shows while it runs.
- The app uses the phone's **unprocessed** microphone source when the phone supports it (this avoids
  noise suppression and automatic gain, which damage bird calls), and otherwise falls back to
  standard sources.
- Audio is analysed on the phone and is never uploaded.
- By default, clips are not saved when a human voice is detected (a Settings option).
- All data stays on the phone unless you export or share it. Android app backup is disabled.

## Install on a phone

1. Get an APK: build one (below) or download it from the GitHub Actions run.
   For almost all modern phones use the **arm64-v8a** APK; the *universal* APK works everywhere but is larger.
2. On the phone, allow installing unknown apps for the app you will open the APK with (Files,
   browser, etc.): *Settings → Apps → Special app access → Install unknown apps*.
3. Copy the APK to the phone and open it to install.
4. Start the app and grant the **microphone**, **location** and **notifications** permissions.

## Field tips

- Hold the phone still, with the microphone pointed toward the habitat. Wind is the biggest problem:
  shelter the phone from it.
- Verify threatened-species detections by listening to the clip (and to the bird) before reporting
  them. Mark records as confirmed or wrong ID.
- To locate a bird, take bearings from two or more spots 30–100 m apart, ideally at a wide angle to
  the bird.
- Calibrate the compass before locating: move the phone in a figure-8 a few times, away from cars,
  fences and other metal.

## Limitations

- The model can only recognise species it was trained on. Some species are missing; for example the
  White-headed Duck (*Oxyura leucocephala*) is not in this model.
- The confidence score is not the probability that the identification is correct. Treat it as a
  ranking and check doubtful records by ear.
- The app uses the FP16 mobile version of the model, which is smaller and faster than the full model
  and may differ slightly from it.
- If the location filter is set to *hide*, genuine vagrants and range expansions will be hidden.
  The default (*mark*) keeps them and labels them "Unusual here".
- Triangulation is only as good as the compass. The app assumes phone compasses are good to about
  ±7°, which is about ±12 m at 100 m. Two bearings always cross somewhere, so take a third to check.
  Only bearings taken within 3 hours of the newest one are combined, because birds move.

## Sensitive data

Locations of endangered species are sensitive: they can attract poachers, collectors or
disturbance. Share exact coordinates only with the responsible conservation authorities, and be
careful when sharing exports or clips that contain positions.

## Building the app

### Requirements

- Android Studio (recent version), **or** JDK 17 plus the Android SDK (platform 36).
- Internet access for the first build (Gradle dependencies and the model download).

### Build

Open the repository root in Android Studio and run the app, or from a terminal:

```
./gradlew assembleRelease
```

The APKs are written to `app/build/outputs/apk/release/`: one per processor type (arm64-v8a,
armeabi-v7a, x86_64) plus a universal APK. arm64-v8a is right for almost all modern phones.

### Optional Google Maps tiles

The app builds and works out of the box without any API key, using the offline local grid plot in
**Locate**. To enable optional Google Maps satellite, hybrid and terrain tiles in **Locate** (with
a one-tap `Map | Plot` toggle and automatic fallback to the offline plot when no key, Google Play
Services or signal is available), provide a **Maps SDK for Android** API key at build time via any
of the following (checked in this order):

1. Gradle project property: `./gradlew assembleRelease -PMAPS_API_KEY=your_key`
2. Environment variable: `MAPS_API_KEY=your_key`
3. `local.properties` in the repository root: `MAPS_API_KEY=your_key` (or `maps.apiKey=your_key`)
4. GitHub Actions repository secret: `MAPS_API_KEY` (passed to the build step in
   `.github/workflows/android.yml`)

### The model download

The model package (about 70 MB) is not stored in the repository. The `fetchModel` Gradle task
downloads it automatically during the build from Zenodo (record 24362980), checks its SHA-256
checksum, caches it in `.model-cache/`, and bundles the audio model, geo-model, labels and licence
files into the APK. Later builds reuse the cached copy.

### Tests

```
./gradlew testDebugUnitTest
```

The model integration test can also run on real recordings: pass `-DsamplesDir=/path/to/samples`,
where the folder contains `chaffinch.f32` and `ibis.f32` (raw 32-bit float, mono, 32 kHz audio).

### Screen renders

The screenshots above are made by `app/src/test/.../render/RenderScreens.kt`, which runs the real
app under Robolectric and captures each screen with Roborazzi. It is skipped in the normal test run;
to regenerate the images:

```
./gradlew testDebugUnitTest --tests '*RenderScreens*' -Drender.out=$PWD/docs/screenshots -DsamplesDir=/path/to/samples
```

### Release signing

If these environment variables are set, the release APK is signed with your key:
`RELEASE_KEYSTORE` (path to the keystore file), `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`,
`RELEASE_KEY_PASSWORD`. Otherwise it is signed with the debug key, which is fine for side-loading
onto your own phones but not for the Play Store.

### Continuous integration

The GitHub Actions workflow `.github/workflows/android.yml` builds and tests the app on every push
and uploads the APKs as a workflow artifact.

## Project layout

```
app/
  build.gradle.kts            app build, incl. the fetchModel task that downloads the model
  src/main/AndroidManifest.xml  permissions, foreground service
  src/main/assets/iucn_status.csv  IUCN category per species
  src/main/java/io/github/alazcelik/birdcall/
    BirdCallApp.kt            app start-up: loads species list and models
    audio/                    microphone capture, resampling, spectrogram, WAV writing
    ml/Models.kt              runs the audio model and the geo-model (ONNX Runtime)
    engine/                   detection rules, record merging, foreground listening service
    data/                     field log (SQLite), species and IUCN data, settings, CSV/GeoJSON export
    location/                 GPS, compass, triangulation
    ui/                       screens: listen, log, species, locate, settings
  src/test/                   unit tests
scripts/build_iucn_status.py  builds iucn_status.csv from Wikidata / iNaturalist / GBIF
.github/workflows/android.yml build and test on GitHub Actions
```

## Credits and licences

- **App code**: MIT licence, see [LICENSE](LICENSE).
- **Model**: BirdNET+ V3.0 Global 10K by the BirdNET team (Cornell Lab of Ornithology / Chemnitz
  University of Technology), Apache-2.0 licence, from Zenodo record 24362980. The model licence is
  copied into the APK as `assets/model/MODEL_LICENSE.txt`.
- This project is **not affiliated with or endorsed by BirdNET**, the Cornell Lab of Ornithology or
  Chemnitz University of Technology. (BirdNET's acceptable-use policy asks derivative apps not to
  imply endorsement.)
- Please follow BirdNET's acceptable-use policy (included in the model package): in particular, do
  not use the app or its data to poach, harass or otherwise harm wildlife.
- If you use results from this app in publications, please cite BirdNET.
