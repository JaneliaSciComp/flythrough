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
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import org.janelia.flythrough.core.Normalization;
import org.janelia.flythrough.core.ViewTransforms;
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
	// --- orientation (applied to the volume, about its centre) ---
	/** Mirror across the x axis: the x axis is the mirror line, so top&harr;bottom. */
	public boolean reflectAcrossX = false;
	/** Mirror across the y axis: left&harr;right. */
	public boolean reflectAcrossY = false;
	/** Clockwise in-plane rotation on screen, in degrees. Applied after the reflections. */
	public double rotationDegrees = 0.0;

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

	/**
	 * The orientation the key points were captured under. A key point maps source
	 * voxels straight to screen positions, so it absorbs the source orientation —
	 * changing {@link #reflectAcrossX} and friends alone leaves captured views
	 * looking exactly as before. Remembering what they were captured under is what
	 * lets {@link #applyOrientationToKeyPoints()} turn them to match. Not
	 * serialized: a saved config is self-consistent by construction.
	 */
	private transient boolean capturedReflectAcrossX;
	private transient boolean capturedReflectAcrossY;
	private transient double capturedRotationDegrees;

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

	/** Record the current orientation as the one the key points belong to. */
	public void markOrientationCaptured() {
		capturedReflectAcrossX = reflectAcrossX;
		capturedReflectAcrossY = reflectAcrossY;
		capturedRotationDegrees = rotationDegrees;
	}

	/** True if the orientation has moved since the key points were captured. */
	public boolean orientationChanged() {
		return capturedReflectAcrossX != reflectAcrossX
				|| capturedReflectAcrossY != reflectAcrossY
				|| capturedRotationDegrees != rotationDegrees;
	}

	/**
	 * Turn already-captured key points to match a changed orientation, so editing
	 * a saved movie's reflection or rotation actually shows. Whatever sat at the
	 * centre of each frame stays there and the image turns around it.
	 *
	 * <p>Call after writing the orientation fields and before anything reads the
	 * key points. A no-op when nothing changed or nothing has been captured.</p>
	 *
	 * @return the number of key points turned
	 */
	public int applyOrientationToKeyPoints() {
		if (!orientationChanged() || keyPoints.isEmpty()) {
			markOrientationCaptured();
			return 0;
		}
		final AffineTransform3D delta = ViewTransforms.orientationDelta(
				capturedReflectAcrossX, capturedReflectAcrossY, capturedRotationDegrees,
				reflectAcrossX, reflectAcrossY, rotationDegrees);
		for (int i = 0; i < keyPoints.size(); ++i) {
			final AffineTransform3D t = keyPoints.get(i).toTransform();
			t.preConcatenate(delta);
			keyPoints.set(i, KeyPoint.of(t));
		}
		markOrientationCaptured();
		return keyPoints.size();
	}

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

	/**
	 * Every file matching a path or glob, in natural order.
	 *
	 * <p>{@code *} and {@code ?} match within one name, {@code **} crosses
	 * directories, so {@code .../panel-*}/{@code movie-config.json} picks up a
	 * whole multi-volume movie. A pattern with no wildcard is just that one file,
	 * and anything that matches nothing comes back empty rather than throwing.</p>
	 */
	public static List<File> matching(final String pattern) throws IOException {

		final String p = pattern.trim();
		if (p.isEmpty())
			return Collections.emptyList();

		if (p.indexOf('*') < 0 && p.indexOf('?') < 0) {
			final File f = new File(p);
			return f.isFile() ? Collections.singletonList(f) : Collections.<File>emptyList();
		}

		// walk from the deepest leading directory that has no wildcard in it
		final Path abs = Paths.get(p).toAbsolutePath();
		Path base = abs.getRoot();
		int wild = 0;
		for (; wild < abs.getNameCount(); ++wild) {
			final String name = abs.getName(wild).toString();
			if (name.indexOf('*') >= 0 || name.indexOf('?') >= 0)
				break;
			base = base == null ? abs.getName(wild) : base.resolve(abs.getName(wild));
		}
		if (base == null || !Files.isDirectory(base))
			return Collections.emptyList();

		final PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + abs);
		final int depth = p.contains("**") ? Integer.MAX_VALUE : Math.max(1, abs.getNameCount() - wild);
		try (final Stream<Path> walk = Files.walk(base, depth)) {
			final List<File> out = new ArrayList<>();
			walk.filter(Files::isRegularFile).filter(matcher::matches).forEach(q -> out.add(q.toFile()));
			out.sort((a, b) -> naturalCompare(a.getAbsolutePath(), b.getAbsolutePath()));
			return out;
		}
	}

	/** Load every config matching a path or glob, in the order {@link #matching} gives. */
	public static List<MovieConfig> loadAll(final String pattern) throws IOException {
		final List<MovieConfig> out = new ArrayList<>();
		for (final File f : matching(pattern))
			out.add(load(f));
		return out;
	}

	/**
	 * Order paths so that {@code panel-2} comes before {@code panel-10}: digit runs
	 * compare as numbers. Plain string order would silently scramble the panels of
	 * a movie with ten or more of them.
	 */
	public static int naturalCompare(final String a, final String b) {
		int i = 0;
		int j = 0;
		while (i < a.length() && j < b.length()) {
			final char ca = a.charAt(i);
			final char cb = b.charAt(j);
			if (Character.isDigit(ca) && Character.isDigit(cb)) {
				final int si = i;
				final int sj = j;
				while (i < a.length() && Character.isDigit(a.charAt(i)))
					++i;
				while (j < b.length() && Character.isDigit(b.charAt(j)))
					++j;
				final String na = stripLeadingZeros(a.substring(si, i));
				final String nb = stripLeadingZeros(b.substring(sj, j));
				if (na.length() != nb.length())
					return na.length() - nb.length();
				final int c = na.compareTo(nb);
				if (c != 0)
					return c;
			} else {
				if (ca != cb)
					return ca - cb;
				++i;
				++j;
			}
		}
		return (a.length() - i) - (b.length() - j);
	}

	private static String stripLeadingZeros(final String digits) {
		int k = 0;
		while (k < digits.length() - 1 && digits.charAt(k) == '0')
			++k;
		return digits.substring(k);
	}

	public static MovieConfig load(final File file) throws IOException {
		try (final FileReader r = new FileReader(file)) {
			final MovieConfig c = gson().fromJson(r, MovieConfig.class);
			if (c.keyPoints == null)
				c.keyPoints = new ArrayList<>();
			if (c.segments == null)
				c.segments = new ArrayList<>();
			c.sourceFile = file;
			c.markOrientationCaptured();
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

		// natural order: panel-2 before panel-10, and leading zeros do not upset it
		assert naturalCompare("panel-2", "panel-10") < 0 : "panel-2 should sort before panel-10";
		assert naturalCompare("panel-10", "panel-9") > 0 : "panel-10 should sort after panel-9";
		assert naturalCompare("panel-02", "panel-2") == 0 : "leading zeros should not matter";
		assert naturalCompare("a/panel-1.json", "a/panel-1.json") == 0 : "equal paths";

		// globbing, over a small tree of panel folders
		final File root = File.createTempFile("glob", "");
		root.delete();
		for (int i = 1; i <= 11; ++i) {
			final File d = new File(root, "panel-" + i);
			d.mkdirs();
			c.save(new File(d, "movie-config.json"));
		}
		new File(root, "notes.txt").createNewFile();

		List<File> m = matching(new File(root, "panel-*/movie-config.json").getPath());
		assert m.size() == 11 : "glob matched " + m.size() + ", expected 11";
		assert m.get(1).getPath().contains("panel-2") : "not in natural order: " + m.get(1);
		assert m.get(10).getPath().contains("panel-11") : "panel-11 should sort last: " + m.get(10);

		m = matching(new File(root, "**/movie-config.json").getPath());
		assert m.size() == 11 : "** glob matched " + m.size();

		// a plain path is just that file; misses and blanks come back empty
		m = matching(new File(root, "panel-3/movie-config.json").getPath());
		assert m.size() == 1 : "plain path matched " + m.size();
		assert matching(new File(root, "panel-*/nope.json").getPath()).isEmpty() : "miss should be empty";
		assert matching(new File(root, "nope.json").getPath()).isEmpty() : "missing file should be empty";
		assert matching("   ").isEmpty() : "blank pattern should be empty";

		assert loadAll(new File(root, "panel-*/movie-config.json").getPath()).size() == 11 : "loadAll";

		// an orientation change has to reach the key points, or editing the
		// reflection / rotation of a saved movie would silently do nothing
		final MovieConfig o = new MovieConfig();
		final AffineTransform3D centred = new AffineTransform3D();   // voxel 0 at the canvas centre
		o.keyPoints.add(KeyPoint.of(centred));
		o.markOrientationCaptured();

		assert o.applyOrientationToKeyPoints() == 0 : "no change should turn nothing";

		o.rotationDegrees = 90;
		assert o.orientationChanged() : "a changed rotation should be noticed";
		assert o.applyOrientationToKeyPoints() == 1 : "the key point should have been turned";
		assert !o.orientationChanged() : "the change should be marked as taken up";

		final AffineTransform3D turned = o.keyPoints.get(0).toTransform();
		final double[] at = new double[3];
		turned.apply(new double[]{0, 0, 0}, at);
		assert Math.abs(at[0]) < 1e-9 && Math.abs(at[1]) < 1e-9 : "the centred voxel drifted off centre";
		turned.apply(new double[]{10, 0, 0}, at);
		assert Math.abs(at[0]) < 1e-9 && Math.abs(at[1] - 10) < 1e-9
				: "90 cw should send (+10,0) to (0,+10), got (" + at[0] + ", " + at[1] + ")";

		// applying it twice must not double-turn
		assert o.applyOrientationToKeyPoints() == 0 : "re-applying should be a no-op";

		// a config with no key points still tracks the orientation
		final MovieConfig empty = new MovieConfig();
		empty.reflectAcrossY = true;
		assert empty.applyOrientationToKeyPoints() == 0 && !empty.orientationChanged() : "empty config";

		System.out.println("MovieConfig self-check OK");
	}
}
