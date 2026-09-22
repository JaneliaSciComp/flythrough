/*
 * Copyright © 2026 Howard Hughes Medical Institute
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice,
 *    this list of conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 * 3. Neither the name of HHMI nor the names of its contributors may be used to
 *    endorse or promote products derived from this software without specific
 *    prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package org.janelia.flythrough;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.janelia.flythrough.core.Normalization;
import org.janelia.flythrough.core.ViewTransforms.KeyPoint;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import net.imglib2.realtransform.AffineTransform3D;

/**
 * The movie definition: dataset + display parameters, ordered key points, and
 * per-segment timing. Serialized to / from a hand-editable JSON file with Gson.
 */
public class MovieConfig {

	/** Motion into a key point: number of frames and acceleration type (0-5). */
	public static class Segment {
		public int frames;
		public int accel;

		public Segment() {}

		public Segment(final int frames, final int accel) {
			this.frames = frames;
			this.accel = accel;
		}
	}

	// --- dataset ---
	public String dataPath = "";
	public String dataGroup = "";       // "" for a root OME-Zarr
	public String scalePrefix = "";     // "" for OME-Zarr (0,1,2…), "s" for N5 (s0,s1…)
	public String moviePath = "";

	/**
	 * Level-0 voxel size to use instead of the dataset's {@code multiscales} metadata,
	 * for datasets whose scale or unit is wrong. One number (isotropic) or three
	 * ({@code x y z}), with an optional unit: {@code "535 nm"}, {@code "0.535"},
	 * {@code "0.2 0.2 0.5 micrometer"}. Blank uses the metadata. Affects only the
	 * scale bar — mipmap ratios and key points are in voxel coordinates.
	 */
	public String voxelSize = "";

	// --- display ---
	public double expansionFactor = 1.0;
	public String normalization = Normalization.CLAHE.name();
	public float claheSlope = 1.5f;
	public int histogramMin = 0;
	public int histogramMax = 65535;
	public boolean invert = false;
	public int screenWidth = 1050;
	public int screenHeight = 750;
	public int fps = 60;

	// --- timeline ---
	public int holdFirstFrames = 0;
	public boolean returnToFirst = false;
	public int returnFrames = 0;
	public int returnAccel = 0;

	/**
	 * The file this config was loaded from, so an edited config is written back
	 * where it came from rather than to the canonical
	 * {@code <moviePath>/movie-config.json}. Transient: never serialized.
	 */
	public transient File sourceFile;

	public List<KeyPoint> keyPoints = new ArrayList<>();
	/**
	 * segments[k] = motion INTO keyPoints[k] (frames + acceleration). The list is
	 * kept index-aligned with {@link #keyPoints} so each key point carries its own
	 * incoming timing (this is what makes reordering in the GUI a single list op).
	 * <p>
	 * <b>segments[0] is never read.</b> keyPoints[0] is the start of the movie, so
	 * it has no incoming motion; its placeholder is normalized to {@code {0, 0}} by
	 * {@link #syncSegments()} so the persisted JSON makes the no-op explicit. The
	 * static pause at the start is set by {@link #holdFirstFrames} instead.
	 */
	public List<Segment> segments = new ArrayList<>();

	/** Where this config is saved: the file it was loaded from, else the canonical path. */
	public File configFile() {
		return sourceFile != null ? sourceFile : new File(moviePath, "movie-config.json");
	}

	public Normalization normalizationEnum() {
		try {
			return Normalization.valueOf(normalization);
		} catch (final Exception e) {
			return Normalization.CLAHE;
		}
	}

	/** Ensure there is exactly one segment per key point (segments[0] a placeholder). */
	public void syncSegments() {
		while (segments.size() < keyPoints.size())
			segments.add(new Segment(120, 0));
		while (segments.size() > keyPoints.size())
			segments.remove(segments.size() - 1);
		// segments[0] is the incoming motion for keyPoints[0], which is the start of
		// the movie and has none: pin it to a no-op so it never carries a misleading
		// value into the saved config (see the field javadoc).
		if (!segments.isEmpty()) {
			segments.get(0).frames = 0;
			segments.get(0).accel = 0;
		}
	}

	// ---- Gson ----

	private static Gson gson() {
		return new GsonBuilder().setPrettyPrinting().create();
	}

	public void save(final File file) throws IOException {
		file.getAbsoluteFile().getParentFile().mkdirs();
		try (final FileWriter w = new FileWriter(file)) {
			gson().toJson(this, w);
		}
	}

	public static MovieConfig load(final File file) throws IOException {
		try (final FileReader r = new FileReader(file)) {
			final MovieConfig c = gson().fromJson(r, MovieConfig.class);
			if (c.keyPoints == null)
				c.keyPoints = new ArrayList<>();
			if (c.segments == null)
				c.segments = new ArrayList<>();
			c.sourceFile = file;
			return c;
		}
	}

	/**
	 * Expanded keyframe timeline ready for
	 * {@link org.janelia.flythrough.core.MovieRenderer#recordMovie}.
	 */
	public static class Timeline {
		public AffineTransform3D[] transforms;
		public int[] frames;
		public int[] accel;
		public int firstTransformIndex = 1;

		public int totalFrames() {
			int sum = 0;
			for (int k = firstTransformIndex; k < frames.length; ++k)
				sum += frames[k];
			return sum;
		}
	}

	/**
	 * Expand key points + segments (+ optional hold and return-to-first) into the
	 * transforms / frames / accel arrays.
	 *
	 * <p>Layout: [anchor K0] [hold K0] [K1] … [Kn-1] ([return K0]). The anchor at
	 * index 0 is never rendered; motion is rendered from index 1 onward.</p>
	 */
	public Timeline buildTimeline() {
		if (keyPoints.isEmpty())
			throw new IllegalStateException("no key points");
		syncSegments();

		final List<AffineTransform3D> t = new ArrayList<>();
		final List<Integer> f = new ArrayList<>();
		final List<Integer> a = new ArrayList<>();

		final AffineTransform3D first = keyPoints.get(0).toTransform();

		// index 0: anchor (not rendered)
		t.add(first.copy());
		f.add(0);
		a.add(0);

		// index 1: hold on the first key point (static frames)
		t.add(first.copy());
		f.add(Math.max(0, holdFirstFrames));
		a.add(0);

		// motion through the remaining key points
		for (int k = 1; k < keyPoints.size(); ++k) {
			t.add(keyPoints.get(k).toTransform());
			final Segment s = segments.get(k);
			f.add(Math.max(0, s.frames));
			a.add(clampAccel(s.accel));
		}

		// optional return to the first key point
		if (returnToFirst) {
			t.add(first.copy());
			f.add(Math.max(0, returnFrames));
			a.add(clampAccel(returnAccel));
		}

		final Timeline tl = new Timeline();
		tl.transforms = t.toArray(new AffineTransform3D[0]);
		tl.frames = f.stream().mapToInt(Integer::intValue).toArray();
		tl.accel = a.stream().mapToInt(Integer::intValue).toArray();
		tl.firstTransformIndex = 1;
		return tl;
	}

	private static int clampAccel(final int accel) {
		return Math.max(0, Math.min(5, accel));
	}

	/** Self-check: {@code java -ea -cp … org.janelia.flythrough.MovieConfig} */
	public static void main(final String... args) throws IOException {

		final MovieConfig c = new MovieConfig();
		c.dataPath = "/data/vol.ome.zarr";
		c.moviePath = "/movies/one";
		c.histogramMin = 250;
		c.histogramMax = 2000;
		c.screenWidth = 800;
		c.screenHeight = 600;
		c.keyPoints.add(new KeyPoint());
		c.keyPoints.add(new KeyPoint());
		c.segments.add(new Segment(99, 4));
		c.segments.add(new Segment(60, 2));

		final File f = File.createTempFile("movie-config", ".json");
		f.deleteOnExit();
		c.save(f);

		// sourceFile must not reach the file, or a copied config would write itself
		// back to wherever the original lived
		final String json = new String(java.nio.file.Files.readAllBytes(f.toPath()));
		assert !json.contains("sourceFile") : "sourceFile was serialized";

		final MovieConfig r = load(f);
		assert f.equals(r.sourceFile) : "load did not record the source file";
		assert r.dataPath.equals(c.dataPath) && r.moviePath.equals(c.moviePath) : "paths lost";
		assert r.histogramMin == 250 && r.histogramMax == 2000 : "clip range lost";
		assert r.screenWidth == 800 && r.screenHeight == 600 : "canvas lost";
		assert r.keyPoints.size() == 2 && r.segments.size() == 2 : "key points lost";
		assert r.segments.get(1).frames == 60 && r.segments.get(1).accel == 2 : "timing lost";

		// segments[0] is the start of the movie and has no incoming motion
		r.syncSegments();
		assert r.segments.get(0).frames == 0 && r.segments.get(0).accel == 0 : "segments[0] not pinned";

		// one segment per key point, whichever way the lists are out of step
		r.keyPoints.add(new KeyPoint());
		r.syncSegments();
		assert r.segments.size() == 3 : "segments not grown";
		r.keyPoints.remove(2);
		r.keyPoints.remove(1);
		r.syncSegments();
		assert r.segments.size() == 1 : "segments not trimmed";

		System.out.println("MovieConfig self-check OK");
	}
}
