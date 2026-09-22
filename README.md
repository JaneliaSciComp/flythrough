# Flythrough

A GUI-driven tool for authoring fly-through movies of large 3D
microscopy volumes stored as **N5** or **OME-Zarr** (including Zarr v3). It is heavily inspired by the hand-edit movie creation workflow in hot-knife.


The general workflow is as follows:
```
setup → intensity/CLAHE preview → interactive keyframe capture → visual verify/reorder → JSON config → headless PNG render
```

Several volumes can also be authored together and rendered side by side into one
movie — see [Multi-volume movies](#3-multi-volume-movies-several-volumes-side-by-side).

## Build

```bash
mvn clean package
```

produces a runnable uber-jar at `target/flythrough-*.jar`.

## Usage

### 1. Author a movie (GUI)

```bash
java -jar target/flythrough-0.0.1-SNAPSHOT.jar
```

- **Setup**: enter the data path, output (movie) directory, expansion factor,
  voxel size (optional), canvas size and FPS. The two path fields accept files/folders dropped from the
  desktop.
- **Intensity**: a BigDataViewer window opens with the defaults. Adjust
  normalization, CLAHE slope, clip min/max and invert, press **Reload preview** to
  see them (the current view is kept), and **OK** when you are happy. The screen
  size can be changed here too — **Apply size** resizes the viewer immediately,
  with no reload, so the movie canvas can be judged against the live image.
- **Navigate**: the same BigDataViewer window; Pan / zoom / scroll to a view you
  like and press **T** to capture it as a key point. Key points are stored, in
  order, as the full viewer transform, so rotation is preserved.
- **Verify**: each key point gets a thumbnail. Set the number of **frames** and
  the **acceleration** curve for each segment between key points, optionally
  **hold** on the first key point, and optionally **return to the first key
  point** at the end. Drag thumbnails to reorder. Save the config and/or render.

### 2. Render from a config (headless)

```bash
java -jar target/flythrough-0.0.1-SNAPSHOT.jar --config movie-config.json
```

Writes `img-0000.png`, `img-0001.png`, … into an `images/` subfolder of the
movie directory (so the frames stay separate from `movie-config.json`).
Assemble into a video with e.g. ffmpeg:

```bash
cd <moviePath>/images
ffmpeg -r 30 -i img-%04d.png -c:v libx264 -pix_fmt yuv420p ../movie.mp4
```

(For a multi-volume movie this is the `combined/images` folder.)

### 3. Multi-volume movies (several volumes side by side)

A multi-volume movie is N independent movies tiled into a grid: each panel has
its own dataset, key points, timing and canvas size, and only the frame index
couples them.

Set the **grid** — rows and columns, both required, no default — and the panels
fill it in reading order: panel 1 top left, then right, wrapping to the next
row. Four panels at 2 × 2 give a square; at 1 × 4 a horizontal strip; at 4 × 1 a
vertical stack. The grid must have at least as many cells as there are panels;
spare cells at the end stay empty, so five panels at 2 × 3 leave the last cell
blank.

Each column is as wide as its widest panel and each row as tall as its tallest,
with panels centred in their cell, so mismatched sizes are letterboxed with
black rather than stretched. The canvas is padded to even dimensions, which
h.264 requires.

#### Authoring from scratch — **New multi-volume…**

Press **New multi-volume…** on the setup page. This runs the same stages as a
single movie, reordered so the panels can be matched before any of them is
committed to:

```
panels → intensity (all at once, comparable) → key points (one panel at a time) → combine
```

- **Panels**: one dataset tab per volume (**Add panel** / **Remove panel**), each
  with its own screen size. The movie output directory, FPS and the grid are
  shared. Then **Open all → Intensity**.

  One directory holds the whole movie — each panel renders into its own
  `panel-N` subfolder, and the tiled frames into `combined`:

  ```
  <movie output directory>/
    panel-1/movie-config.json, images/img-0000.png, …
    panel-2/movie-config.json, images/…
    combined/images/img-0000.png, …
  ```

  The subfolders are numbered in tab order, so reusing a directory for a movie
  with fewer panels leaves the old higher-numbered folders behind.
- **Intensity**: every panel's viewer opens, and the tabs switch from dataset
  settings to intensity controls — one window, one tab per panel, so
  normalization, CLAHE slope, clipping and invert can be tuned *against each
  other*. **Reload preview** rebuilds that panel's viewer. **Screen size** can
  also be changed here and applies live without a reload, so panel sizes can be
  judged against each other in the grid. **Compare layout** tiles what the
  viewers are showing right now, which is how you tell whether the panels match
  and whether the grid looks right. Then **Done → Key points**
  (which reloads first if a tab was edited but never previewed).
- **Key points**: the panels are walked one at a time through the ordinary
  navigate (press **T**) and verify stages. The panel's viewer is raised to the
  front as its turn starts, and every window is labelled with it — the viewer
  windows are named `Panel 2 — fused.ome.zarr`, and the stage windows
  `Panel 2 of 4 – Navigate` / `– Verify`. **Done → next panel** saves that
  panel's `movie-config.json` and moves on.
- **Combine**: the saved configs are handed to the multi-volume window below.

#### Combining configs you already have — **Combine configs…**

If the panels were authored separately as ordinary single movies, press
**Combine configs…** instead: add the configs, set the grid, use **Preview** to
see them composited at a given key point index, reorder with ◀ ▶, then
**Render all & compose**. **Compose only** re-tiles frames that are already rendered, so you can
iterate on the layout without re-rendering.

When combining configs authored separately, give each one a **different movie
output directory** — panels sharing one would overwrite each other's frames, and
both entry points refuse to run if they do. (Authoring from scratch handles this
for you with the `panel-N` subfolders.)

Headless:

```bash
java -jar target/flythrough-0.0.1-SNAPSHOT.jar \
    --multi top-left.json top-right.json bottom-left.json bottom-right.json \
    --rows 2 --columns 2 --out combined
```

Each config renders to its own `images/` folder as usual; the tiled frames go to
`<out>/images`. Panels of unequal length hold their last frame, so the composite
is as long as the longest. `--rows` and `--columns` are both required, and the
layout is checked before any rendering starts.

## Config file

`movie-config.json` (written to the movie directory) is hand-editable for fine
control:

```json
{
  "dataPath": "/path/to/fused.ome.zarr",
  "moviePath": "/path/to/output",
  "voxelSize": "535 nm",
  "expansionFactor": 30.0,
  "normalization": "CLAHE",
  "claheSlope": 1.5,
  "histogramMin": 250,
  "histogramMax": 2000,
  "screenWidth": 1050,
  "screenHeight": 750,
  "fps": 30,
  "holdFirstFrames": 120,
  "returnToFirst": true,
  "returnFrames": 120,
  "returnAccel": 3,
  "keyPoints": [
    { "transform": [ 0.117432, 0.0, 0.0, -4875.53, 0.0, 0.117432, 0.0, -393.13, 0.0, 0.0, 0.117432, -3181.94 ] }
  ],
  "segments": [
    { "frames": 0, "accel": 0 }
  ]
}
```

- `keyPoints[i].transform` is the full viewer transform as 12 row-packed doubles
  (`m00, m01, m02, m03, m10, …, m23`). Storing the full matrix — rather than a
  centre + zoom — preserves rotation and any orientation of the captured view.
  It is the movie-space viewer transform with the canvas-centre translation
  removed; the renderer adds the canvas centre back, so it is independent of the
  movie canvas size.
- `segments[k]` (`frames` + `accel`) is the motion **into** `keyPoints[k]`, i.e.
  from `keyPoints[k-1]` → `keyPoints[k]`. The list is kept the same length as
  `keyPoints` so each key point owns its incoming timing. **`segments[0]` is never
  read** — `keyPoints[0]` is the start of the movie and has no incoming motion, so
  it is always written as `{ "frames": 0, "accel": 0 }`. To pause on the first key
  point, use `holdFirstFrames`, not `segments[0]`.
- Acceleration types: `0` symmetric, `1` slow start, `2` slow end,
  `3` soft symmetric, `4` soft slow start, `5` soft slow end.

- `voxelSize` overrides the level-0 voxel size the scale bar is computed from, for
  datasets whose `multiscales` scale or unit is wrong (BigStitcher-Spark fusions, for
  instance, can end up claiming `1.0 micrometer`). One number (isotropic) or three
  (`x y z`), with an optional unit: `"535 nm"`, `"0.535"`, `"0.2 0.2 0.5 micrometer"`.
  Blank uses the metadata. It affects **only** the scale bar — mipmap ratios come from
  level-to-level ratios and key points are stored in voxel coordinates, so changing it
  never invalidates a captured movie.

Per-level scale / anisotropy is read automatically from the dataset's OME-NGFF
`multiscales` metadata — there is no anisotropy parameter. The spatial `unit` from
that metadata drives the scale bar: metric units (OME-NGFF spells them out,
`"micrometer"`, `"nanometer"`, `"centimeter"`, …) are converted to micrometres, which
BigDataViewer then labels as nm / µm / mm / m as appropriate. Non-metric units are
passed through as-is. The bar is in units of the sample *before* expansion, i.e.
voxel size divided by `expansionFactor`.

## Scope

- Single channel (grayscale) to start.
- PNG frame-sequence output (no built-in video encoding).
- Multi-volume panels share no timing — match their frame counts by hand if you
  don't want the short ones to freeze.

## License

BSD 3-Clause. Copyright © 2026 Howard Hughes Medical Institute. See
[`LICENSE`](LICENSE).
