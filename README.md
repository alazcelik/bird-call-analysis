# bird-call-analysis

**Bird Call Locator** – an offline phone app for finding endangered birds by their calls.

It runs entirely on the phone (no internet, no server, no cloud AI). Once installed it:

1. **Listens** to the microphone and shows a live spectrogram.
2. **Detects** every sound that rises clearly above the background noise (0.5–10 kHz).
3. **Recognises** target species by comparing each sound with reference calls you load
   (noise-normalised log-mel spectra + dynamic time warping).
4. **Logs** each match with time, GPS position, compass heading and the audio clip.
5. **Locates** the bird: take compass bearings toward the call from two or more spots and the
   app triangulates its position, then guides you to it (distance + turn left/right).
6. **Exports** detections as CSV / GeoJSON (for QGIS, ArcGIS, Google Earth) and clips as WAV.

## Install on a phone

The app is a Progressive Web App: plain HTML/JS, nothing to compile.

1. Host the `app/` folder over HTTPS. Phones only allow microphone access on HTTPS pages. The easiest
   way is GitHub Pages: in the repository settings go to **Pages → Source: GitHub Actions** and
   merge to `main`. The workflow in `.github/workflows/pages.yml` runs the tests and publishes `app/`.
2. Open the page once **with internet** on the phone (Chrome on Android, Safari on iOS).
3. **Add to Home screen** (Android: ⋮ menu → *Install app*; iOS: Share → *Add to Home Screen*).
4. From then on it works in airplane mode. The header shows **works offline** once everything is cached.

To try it on a computer: `npm run serve`, then open <http://localhost:8080>.

## Field workflow

1. **Library tab**: add each target species (name, IUCN status), then load 2–10 clean reference
   recordings of its calls/songs (WAV, MP3, M4A, OGG). Calls are cut out automatically and saved as
   templates. Use **Export library** to share the same library with your team.
2. **Listen tab**: press Start, keep the phone still with the microphone facing the habitat.
   Matches above the threshold beep/vibrate and are saved.
3. **Detections tab**: play back, **Confirm** or **Reject**. Real field calls can be added as extra
   references (*Use as reference for…*), which improves recognition at your site.
4. **Locate tab**: while the bird calls, point the top of the phone toward it and tap **Add bearing**.
   Move 30–100 m sideways and repeat. With two or more bearings you get an estimated position, its
   uncertainty, and live guidance to it. Without a phone compass, type bearings from a hand compass.

## How recognition works and its limits

- Detection uses an adaptive noise floor. *Sensitivity* sets how many dB above the floor a sound must be.
- Each detected sound is matched against every template with subsequence DTW, which tolerates
  ±50 % tempo change and background noise. The score (0–100 %) is the best similarity per species.
- This is **template matching, not a trained neural network**. It works well for species with
  stereotyped calls and when references come from the same region. It can confuse similar-sounding
  species, so verify detections by ear before reporting them.
- An on-device model such as BirdNET (TFLite) could be added later for broad species coverage. Check its
  licence first: BirdNET models are CC BY-NC-SA.

## Data protection

Locations of endangered species are sensitive and can attract poachers or disturbance. All data
(library, detections, audio, bearings) stays in the phone's local storage (IndexedDB) unless you
export it. Share exact coordinates only with the responsible conservation authorities.

## Project layout

```
app/                    the installable web app (deploy this folder)
  index.html, style.css
  manifest.webmanifest  home-screen install info
  sw.js                 service worker: offline cache
  js/dsp.js             FFT, mel filterbank, feature extraction, WAV encoding
  js/detector.js        streaming acoustic event detector
  js/matcher.js         template creation + DTW matching
  js/match-worker.js    runs matching in a background thread
  js/locate.js          bearing triangulation and geodesy
  js/sensors.js         microphone, GPS, compass
  js/store.js           IndexedDB storage
  js/app.js             user interface
tests/                  unit tests (node --test)
```

Run the tests with `npm test` (Node 18+). They cover the FFT, detection, species matching on
synthetic calls, triangulation and WAV encoding.
