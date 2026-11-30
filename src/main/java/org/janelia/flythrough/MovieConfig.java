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

import org.janelia.flythrough.core.Annotation;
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

	/**
	 * A caption shown over the top of the frame for a span of the movie — a
	 * dataset name, a stage label. Spans are given in key points, not frames, so
	 * they survive retiming.
	 */
	public static class Label {
		/** The text. Blank draws nothing. */
		public String text = "";
		/** First key point the caption is shown from, inclusive. 0 is the start of the movie. */
		public int fromKeyPoint = 0;
		/** Key point the caption is shown until, exclusive. -1 runs to the end of the movie. */
		public int toKeyPoint = -1;
		/**
		 * Cap on the font size in pixels. 0 sizes it from the frame height; either way
		 * it shrinks further if the text would not fit across the frame.
		 */
		public int fontSize = 0;

		public Label() {}

		public Label(final String text, final int fromKeyPoint, final int toKeyPoint) {
			this.text = text;
			this.fromKeyPoint = fromKeyPoint;
			this.toKeyPoint = toKeyPoint;
		}
	}

	/**
	 * One channel of a multi-channel volume, composited additively in its color.
	 * Uses the top-level CLAHE slope, invert and orientation.
	 */
	public static class Channel {
		/** Index along the channel axis (OME-Zarr {@code c}). */
		public int index = 0;
		/** Display color as {@code #rrggbb}. */
		public String color = "#ffffff";
		public String normalization = Normalization.CLAHE.name();
		public int histogramMin = 0;
		public int histogramMax = 65535;

		public Channel() {}

		public Channel(final int index, final String color, final Normalization normalization, final int histogramMin, final int histogramMax) {
			this.index = index;
			this.color = color;
			this.normalization = normalization.name();
			this.histogramMin = histogramMin;
			this.histogramMax = histogramMax;
		}

		public Normalization normalizationEnum() {
			try {
				return Normalization.valueOf(normalization);
			} catch (final Exception e) {
				return Normalization.CLAHE;
			}
		}

		public int rgb() {
			return Integer.parseInt(color.replace("#", ""), 16);
		}
	}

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

	/**
	 * Frames rendered concurrently. 0 picks a value from the core count.
	 *
	 * <p>Worth tuning: with CLAHE the cost is dominated by lazily computing image
	 * blocks, so the useful setting depends on how much of that is CPU and how
	 * much is waiting on storage. Raise it when the data sits on a slow or remote
	 * mount, lower it if memory is tight — each concurrent frame holds its own
	 * render buffer.</p>
	 */
	public int renderThreads = 0;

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
	 * lets {@link #applyOrientationToKeyPoints()} turn them to match. Saved, so a
	 * hand edit of the orientation fields in the JSON still turns the views on
	 * load; a file without it is taken to be self-consistent.
	 */
	private Orientation keyPointOrientation;

	/** The orientation fields, as a value. */
	public static class Orientation {
		public boolean reflectAcrossX;
		public boolean reflectAcrossY;
		public double rotationDegrees;
	}

	/**
	 * Channels to composite. Empty shows channel 0 in white with the top-level
	 * normalization and clip range.
	 */
	public List<Channel> channels = new ArrayList<>();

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

	/** Captions drawn over the top of the frame; see {@link Label}. Later entries win where they overlap. */
	public List<Label> labels = new ArrayList<>();

	/**
	 * A color key in the top-right corner: a swatch of each listed channel's
	 * color with its name. Shown from one key point up to, but not including,
	 * another, like a caption. Null for none.
	 */
	public Legend legend;

	public static class Legend {
		public static class Entry {
			/** Channel index (OME-Zarr {@code c}); the swatch takes that channel's color. */
			public int channel;
			public String text = "";

			public Entry() {}

			public Entry(final int channel, final String text) {
				this.channel = channel;
				this.text = text;
			}
		}

		public List<Entry> entries = new ArrayList<>();
		/** First key point the legend is shown from, inclusive. */
		public int fromKeyPoint = 0;
		/** Key point the legend is shown until, exclusive. -1 runs to the end of the movie. */
		public int toKeyPoint = -1;
	}

	/** Record the current orientation as the one the key points belong to. */
	public void markOrientationCaptured() {
		keyPointOrientation = new Orientation();
		keyPointOrientation.reflectAcrossX = reflectAcrossX;
		keyPointOrientation.reflectAcrossY = reflectAcrossY;
		keyPointOrientation.rotationDegrees = rotationDegrees;
	}

	/** True if the orientation has moved since the key points were captured. */
	public boolean orientationChanged() {
		return keyPointOrientation == null
				|| keyPointOrientation.reflectAcrossX != reflectAcrossX
				|| keyPointOrientation.reflectAcrossY != reflectAcrossY
				|| keyPointOrientation.rotationDegrees != rotationDegrees;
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
		if (keyPointOrientation == null || !orientationChanged() || keyPoints.isEmpty()) {
			markOrientationCaptured();
			return 0;
		}
		final AffineTransform3D delta = ViewTransforms.orientationDelta(
				keyPointOrientation.reflectAcrossX, keyPointOrientation.reflectAcrossY, keyPointOrientation.rotationDegrees,
				reflectAcrossX, reflectAcrossY, rotationDegrees);
		for (int i = 0; i < keyPoints.size(); ++i) {
			final AffineTransform3D t = keyPoints.get(i).toTransform();
			t.preConcatenate(delta);
			// in place, so the key point keeps its channel visibility
			keyPoints.get(i).transform = t.getRowPackedCopy();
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

	/**
	 * The rendered frame index at which {@code keyPoints[k]} is on screen.
	 *
	 * <p>Frame 0 is the start of the movie, where key point 0 sits for
	 * {@link #holdFirstFrames} frames; each later key point arrives after its own
	 * incoming segment. This is what lets a caption be given in key points and
	 * still land on the right frames after the timing is changed.</p>
	 */
	public int frameAtKeyPoint(final int k) {
		if (k <= 0)
			return 0;
		int frame = holdAt(0);
		for (int j = 1; j <= k && j < segments.size(); ++j) {
			frame += Math.max(0, segments.get(j).frames);
			if (j < k)
				frame += holdAt(j);
		}
		return frame;
	}

	/** Frames the movie pauses on {@code keyPoints[k]}: {@link #holdFirstFrames} for the first, {@link KeyPoint#holdFrames} after. */
	public int holdAt(final int k) {
		if (k == 0)
			return Math.max(0, holdFirstFrames);
		return k < keyPoints.size() ? Math.max(0, keyPoints.get(k).holdFrames) : 0;
	}

	/**
	 * The channels the viewer shows, in source order: {@link #channels}, or with
	 * none listed, channel 0 in white from the top-level settings.
	 */
	public List<Channel> displayChannels() {
		return channels.isEmpty()
				? Collections.singletonList(new Channel(0, "#ffffff", normalizationEnum(), histogramMin, histogramMax))
				: channels;
	}

	/** 1 for each displayed channel shown at {@code kp}, 0 for each it hides; in source order. */
	public float[] channelWeights(final KeyPoint kp) {
		final List<Channel> shown = displayChannels();
		final float[] w = new float[shown.size()];
		for (int i = 0; i < w.length; ++i)
			w[i] = kp.isHidden(shown.get(i).index) ? 0 : 1;
		return w;
	}

	/**
	 * The raw range {@code ch}'s source is clipped to 8 bit with: its own range,
	 * widened to cover every key point's override so each can be shown from it.
	 * With no overrides this is just the channel's range, as before.
	 */
	public int[] sourceRange(final Channel ch) {
		int lo = ch.histogramMin, hi = ch.histogramMax;
		if (ch.normalizationEnum() == Normalization.NONE)
			for (final KeyPoint kp : keyPoints) {
				final int[] r = kp.rangeFor(ch.index);
				if (r != null) {
					lo = Math.min(lo, r[0]);
					hi = Math.max(hi, r[1]);
				}
			}
		return new int[]{lo, hi};
	}

	/**
	 * Display range of each displayed channel at {@code kp}, in the 0-255 units of
	 * its clipped source ({@link #sourceRange}): {@code {lo0, hi0, lo1, hi1, …}} in
	 * source order. {@code {0, 255}} where the key point does not override it.
	 */
	public float[] channelRanges(final KeyPoint kp) {
		final List<Channel> shown = displayChannels();
		final float[] r = new float[2 * shown.size()];
		for (int i = 0; i < shown.size(); ++i) {
			final Channel ch = shown.get(i);
			final int[] src = sourceRange(ch);
			final int[] own = ch.normalizationEnum() == Normalization.NONE ? kp.rangeFor(ch.index) : null;
			final int[] want = own != null ? own : new int[]{ch.histogramMin, ch.histogramMax};
			final double span = Math.max(1, src[1] - src[0]);
			r[2 * i] = (float) (255 * (want[0] - src[0]) / span);
			r[2 * i + 1] = (float) (255 * (want[1] - src[0]) / span);
		}
		return r;
	}

	/** Whether the legend is up at {@code keyPoints[k]}. For previews and thumbnails. */
	public boolean legendAtKeyPoint(final int k) {
		return legend != null && !legend.entries.isEmpty() && k >= legend.fromKeyPoint
				&& (legend.toKeyPoint < 0 || k < legend.toKeyPoint);
	}

	/** Each legend entry's swatch color: its channel's, or white for a channel that isn't shown. */
	public java.awt.Color[] legendColors() {
		final java.awt.Color[] c = new java.awt.Color[legend == null ? 0 : legend.entries.size()];
		for (int i = 0; i < c.length; ++i) {
			c[i] = java.awt.Color.WHITE;
			for (final Channel ch : displayChannels())
				if (ch.index == legend.entries.get(i).channel)
					c[i] = new java.awt.Color(ch.rgb());
		}
		return c;
	}

	/** Each legend entry's text, in order. */
	public String[] legendTexts() {
		final String[] t = new String[legend == null ? 0 : legend.entries.size()];
		for (int i = 0; i < t.length; ++i)
			t[i] = legend.entries.get(i).text;
		return t;
	}

	/** The caption in force at {@code keyPoints[k]}, or null. For previews and thumbnails. */
	public String captionAtKeyPoint(final int k) {
		String caption = null;
		for (final Label label : labels) {
			if (label.text == null || label.text.trim().isEmpty())
				continue;
			final int to = label.toKeyPoint < 0 ? Integer.MAX_VALUE : label.toKeyPoint;
			if (k >= label.fromKeyPoint && k < to)
				caption = label.text;
		}
		return caption;
	}

	/** The font-size cap of the caption in force at {@code keyPoints[k]}, or 0 for auto. */
	public int captionFontSizeAtKeyPoint(final int k) {
		int size = 0;
		for (final Label label : labels) {
			if (label.text == null || label.text.trim().isEmpty())
				continue;
			final int to = label.toKeyPoint < 0 ? Integer.MAX_VALUE : label.toKeyPoint;
			if (k >= label.fromKeyPoint && k < to)
				size = label.fontSize;
		}
		return size;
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
			if (c.labels == null)
				c.labels = new ArrayList<>();
			c.sourceFile = file;
			// turns the key points if the orientation was hand-edited since they were saved
			c.applyOrientationToKeyPoints();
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
		/** Caption per rendered frame, null where there is none. Indexed like the PNG sequence. */
		public String[] captions;
		/** Whether the legend is drawn on each rendered frame; see {@link MovieConfig#legend}. */
		public boolean[] legendShown;
		/** The legend's swatch colors and texts, in order. */
		public java.awt.Color[] legendColors;
		public String[] legendTexts;
		/** Font-size cap per rendered frame, 0 for auto. */
		public int[] captionFontSizes;
		/** Key-point annotations per rendered frame, null where there are none; see {@link KeyPoint#annotations}. */
		public List<Annotation>[] annotations;
		/** Opacity of the annotations' text and arrows per rendered frame: on only during the hold. */
		public float[] labelOpacity;
		/** Opacity of the darkening behind the text per rendered frame: eases in over the pan to the key point and out over the pan away. */
		public float[] shadeOpacity;
		/**
		 * Per rendered frame, the frame whose view the annotations were laid out on
		 * (their key point's), so the renderer can keep the darkening on the same
		 * tissue while the camera is still moving; -1 where there are none.
		 */
		public int[] annotationAnchor;
		/**
		 * Channel weights at each entry of {@link #transforms}, from
		 * {@link MovieConfig#channelWeights}. The renderer eases between neighbours,
		 * so a channel switched on or off at a key point fades over its incoming segment.
		 */
		public float[][] channelWeights;
		/** Channel display ranges at each entry of {@link #transforms}, from {@link MovieConfig#channelRanges}; eased like the weights. */
		public float[][] channelRanges;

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
		final List<float[]> w = new ArrayList<>();
		final List<float[]> r = new ArrayList<>();

		final AffineTransform3D first = keyPoints.get(0).toTransform();
		final float[] firstWeights = channelWeights(keyPoints.get(0));
		final float[] firstRanges = channelRanges(keyPoints.get(0));

		// index 0: anchor (not rendered)
		t.add(first.copy());
		f.add(0);
		a.add(0);
		w.add(firstWeights);
		r.add(firstRanges);

		// index 1: hold on the first key point (static frames)
		t.add(first.copy());
		f.add(Math.max(0, holdFirstFrames));
		a.add(0);
		w.add(firstWeights);
		r.add(firstRanges);

		// motion through the remaining key points
		for (int k = 1; k < keyPoints.size(); ++k) {
			final AffineTransform3D kt = keyPoints.get(k).toTransform();
			final float[] kw = channelWeights(keyPoints.get(k));
			final float[] kr = channelRanges(keyPoints.get(k));
			t.add(kt);
			final Segment s = segments.get(k);
			f.add(Math.max(0, s.frames));
			a.add(clampAccel(s.accel));
			w.add(kw);
			r.add(kr);
			// a still entry: the same view again, reached over the hold
			if (holdAt(k) > 0) {
				t.add(kt.copy());
				f.add(holdAt(k));
				a.add(0);
				w.add(kw);
				r.add(kr);
			}
		}

		// optional return to the first key point
		if (returnToFirst) {
			t.add(first.copy());
			f.add(Math.max(0, returnFrames));
			a.add(clampAccel(returnAccel));
			w.add(firstWeights);
			r.add(firstRanges);
		}

		final Timeline tl = new Timeline();
		tl.transforms = t.toArray(new AffineTransform3D[0]);
		tl.frames = f.stream().mapToInt(Integer::intValue).toArray();
		tl.accel = a.stream().mapToInt(Integer::intValue).toArray();
		tl.firstTransformIndex = 1;
		tl.channelWeights = w.toArray(new float[0][]);
		tl.channelRanges = r.toArray(new float[0][]);
		tl.captions = new String[tl.totalFrames()];
		tl.captionFontSizes = new int[tl.captions.length];
		paintCaptions(tl);
		paintAnnotations(tl);
		tl.legendShown = new boolean[tl.captions.length];
		tl.legendColors = legendColors();
		tl.legendTexts = legendTexts();
		if (legend != null && !legend.entries.isEmpty()) {
			final int from = Math.max(0, Math.min(tl.legendShown.length, frameAtKeyPoint(legend.fromKeyPoint)));
			final int to = legend.toKeyPoint < 0 ? tl.legendShown.length
					: Math.max(from, Math.min(tl.legendShown.length, frameAtKeyPoint(legend.toKeyPoint)));
			java.util.Arrays.fill(tl.legendShown, from, to, true);
		}
		return tl;
	}

	/** Lay each label's key-point span onto the frames it covers. */
	private void paintCaptions(final Timeline tl) {
		for (final Label label : labels) {
			if (label.text == null || label.text.trim().isEmpty())
				continue;
			final int from = Math.max(0, Math.min(tl.captions.length, frameAtKeyPoint(label.fromKeyPoint)));
			final int to = label.toKeyPoint < 0
					? tl.captions.length
					: Math.max(from, Math.min(tl.captions.length, frameAtKeyPoint(label.toKeyPoint)));
			for (int i = from; i < to; ++i) {
				tl.captions[i] = label.text;
				tl.captionFontSizes[i] = label.fontSize;
			}
		}
	}

	/** Seconds over which the darkening behind annotations eases in while panning to their key point, and out (at the same pace) while panning away. */
	public static final double SHADE_FADE_SECONDS = 4;

	/**
	 * Lay each key point's annotations onto the frames around its hold. The
	 * darkening is meant to go unnoticed: it sits on the tissue (see
	 * {@link Timeline#annotationAnchor}) and eases in over the last
	 * {@link #SHADE_FADE_SECONDS} of the pan in, so tissue that enters the frame
	 * already carries it, and eases out the same way over the pan away. The labels
	 * switch on when the camera stops and off when the hold ends. A short segment
	 * shortens its fade rather than reaching into the next key point.
	 */
	@SuppressWarnings("unchecked")
	private void paintAnnotations(final Timeline tl) {
		final int n = tl.captions.length;
		tl.annotations = new List[n];
		tl.labelOpacity = new float[n];
		tl.shadeOpacity = new float[n];
		tl.annotationAnchor = new int[n];
		java.util.Arrays.fill(tl.annotationAnchor, -1);
		final int fade = (int) Math.round(SHADE_FADE_SECONDS * Math.max(1, fps));
		for (int k = 0; k < keyPoints.size(); ++k) {
			final List<Annotation> a = keyPoints.get(k).annotations;
			if (a == null || a.isEmpty())
				continue;
			final int from = frameAtKeyPoint(k);
			final int hold = holdAt(k);
			final int end = from + hold;
			final int fadeIn = k == 0 ? 0 : Math.min(fade, from - (frameAtKeyPoint(k - 1) + holdAt(k - 1)));
			final int next = k + 1 < keyPoints.size() ? frameAtKeyPoint(k + 1) : n;
			final int fadeOut = Math.max(0, Math.min(fade, next - end));
			for (int i = Math.max(0, from - fadeIn); i < Math.min(n, end + fadeOut); ++i) {
				tl.annotations[i] = a;
				tl.annotationAnchor[i] = Math.min(from, n - 1);
				tl.shadeOpacity[i] = i < from
						? smooth((i - (from - fadeIn) + 1) / (float) (fadeIn + 1))
						: i < end ? 1 : smooth((end + fadeOut - i) / (float) (fadeOut + 1));
				if (i >= from && i < end)
					tl.labelOpacity[i] = 1;
			}
		}
	}

	/** Smoothstep, so a fade eases in and out instead of starting and stopping abruptly. */
	private static float smooth(final float t) {
		return t * t * (3 - 2 * t);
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
		c.channels.add(new Channel(2, "#ff00ff", Normalization.NONE, 10, 125));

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
		assert r.channels.size() == 1 && r.channels.get(0).index == 2 && r.channels.get(0).rgb() == 0xff00ff
				&& r.channels.get(0).histogramMax == 125 : "channels lost";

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

		// hand-editing the rotation in a saved file has to turn the views on load
		final File saved = new File(root, "orientation.json");
		o.save(saved);
		final String savedJson = new String(java.nio.file.Files.readAllBytes(saved.toPath()));
		java.nio.file.Files.write(saved.toPath(), savedJson.replace("\"rotationDegrees\": 90.0,", "\"rotationDegrees\": 180.0,").getBytes());
		final MovieConfig edited = load(saved);
		assert edited.rotationDegrees == 180 : "the hand edit did not stick";
		edited.keyPoints.get(0).toTransform().apply(new double[]{10, 0, 0}, at);
		assert Math.abs(at[0] + 10) < 1e-9 && Math.abs(at[1]) < 1e-9
				: "hand-edited rotation was not applied on load, got (" + at[0] + ", " + at[1] + ")";

		// captions are given in key points and resolved to frames, so retiming moves
		// them with the movie instead of leaving them on stale frame numbers
		final MovieConfig cap = new MovieConfig();
		for (int i = 0; i < 4; ++i)
			cap.keyPoints.add(new KeyPoint());
		cap.segments.add(new Segment(0, 0));
		cap.segments.add(new Segment(100, 0));
		cap.segments.add(new Segment(50, 0));
		cap.segments.add(new Segment(30, 0));
		cap.holdFirstFrames = 10;

		assert cap.frameAtKeyPoint(0) == 0 : "key point 0 is the start of the movie";
		assert cap.frameAtKeyPoint(1) == 110 : "hold + segment 1, got " + cap.frameAtKeyPoint(1);
		assert cap.frameAtKeyPoint(2) == 160 : "through segment 2, got " + cap.frameAtKeyPoint(2);
		assert cap.frameAtKeyPoint(3) == 190 : "through segment 3, got " + cap.frameAtKeyPoint(3);

		// "from the start until key point 2" covers frames 0..159
		cap.labels.add(new Label("Dataset A", 0, 2));
		Timeline ct = cap.buildTimeline();
		assert ct.captions.length == 190 : "caption track length " + ct.captions.length;
		assert "Dataset A".equals(ct.captions[0]) : "caption missing at the first frame";
		assert "Dataset A".equals(ct.captions[159]) : "caption missing at the last frame of the span";
		assert ct.captions[160] == null : "caption ran past key point 2";
		assert "Dataset A".equals(cap.captionAtKeyPoint(0)) && cap.captionAtKeyPoint(2) == null : "key point lookup";

		// retiming moves the span with it, rather than stranding it on old frames
		cap.segments.get(1).frames = 200;
		ct = cap.buildTimeline();
		assert "Dataset A".equals(ct.captions[259]) && ct.captions[260] == null : "span did not follow the retime";

		// -1 runs to the end, including the return leg
		cap.labels.clear();
		cap.labels.add(new Label("All the way", 1, -1));
		cap.returnToFirst = true;
		cap.returnFrames = 20;
		ct = cap.buildTimeline();
		assert ct.captions[ct.captions.length - 1] != null : "-1 should run to the last frame";
		assert ct.captions[209] == null : "should not start before key point 1";

		// blank text draws nothing, and later labels win where they overlap.
		// layout here: hold 10, then key points at frames 210 / 260 / 290, 310 total
		cap.labels.clear();
		cap.labels.add(new Label("   ", 0, -1));
		cap.labels.add(new Label("First", 0, 2));
		cap.labels.add(new Label("Second", 1, 2));
		ct = cap.buildTimeline();
		assert "First".equals(ct.captions[0]) : "blank label should not paint over the first";
		assert "First".equals(ct.captions[209]) : "first label should hold up to key point 1";
		assert "Second".equals(ct.captions[210]) : "later label should win from where it starts";
		assert "Second".equals(ct.captions[259]) : "later label should win the whole overlap";
		assert ct.captions[260] == null : "both labels end at key point 2";

		// a hold on key point 1 pauses there, shows its annotations through the pause
		// (fading in and out over the motion either side), and pushes everything
		// after it (captions included) back by its length
		cap.labels.clear();
		cap.labels.add(new Label("Later", 2, 3));
		cap.keyPoints.get(1).holdFrames = 40;
		cap.keyPoints.get(1).annotations = new ArrayList<>();
		cap.keyPoints.get(1).annotations.add(new Annotation("Here", 10, 10, null));
		assert cap.frameAtKeyPoint(1) == 210 && cap.frameAtKeyPoint(2) == 300 : "hold should delay key point 2, got " + cap.frameAtKeyPoint(2);
		ct = cap.buildTimeline();
		assert ct.totalFrames() == 350 : "hold adds its frames, got " + ct.totalFrames();
		// 60 fps: a 4 s (240-frame) fade, but the pan in is only 200 frames and the pan out 50, so both shrink to fit
		assert ct.annotations[9] == null && ct.annotations[10] != null : "darkening should start with the 200-frame pan in";
		assert ct.shadeOpacity[10] < 0.01 && ct.shadeOpacity[110] > 0.3 && ct.shadeOpacity[110] < 0.7
				&& ct.shadeOpacity[209] > 0.99 : "darkening should rise smoothly through the pan in";
		assert ct.shadeOpacity[210] == 1 && ct.shadeOpacity[249] == 1 : "darkening at full strength through the hold";
		assert ct.shadeOpacity[250] < 1 && ct.shadeOpacity[299] < 0.01 && ct.annotations[299] != null
				&& ct.annotations[300] == null : "darkening should fit the 50-frame pan out and end at key point 2";
		assert ct.labelOpacity[209] == 0 && ct.labelOpacity[210] == 1 && ct.labelOpacity[249] == 1 && ct.labelOpacity[250] == 0
				: "labels switch on for exactly the hold";
		assert ct.annotationAnchor[150] == 210 && ct.annotationAnchor[280] == 210 && ct.annotationAnchor[300] == -1
				: "the darkening is laid out on key point 1's own frame";
		assert "Later".equals(ct.captions[300]) && ct.captions[299] == null : "caption should follow the hold";

		// the legend covers its key-point span like a caption, holds included
		cap.legend = new Legend();
		cap.legend.entries.add(new Legend.Entry(1, "Pre"));
		cap.legend.toKeyPoint = 2;
		final Timeline lt = cap.buildTimeline();
		assert lt.legendShown[0] && lt.legendShown[299] && !lt.legendShown[300] : "legend should run from the start to key point 2";
		assert cap.legendAtKeyPoint(1) && !cap.legendAtKeyPoint(2) : "legend key point lookup";
		assert lt.legendColors.length == 1 && java.awt.Color.WHITE.equals(lt.legendColors[0]) : "an unshown channel's swatch is white";
		cap.legend = null;
		final int hk = 1 + 2; // anchor, start hold, K1, then K1's hold
		assert java.util.Arrays.equals(ct.transforms[hk].getRowPackedCopy(), ct.transforms[hk - 1].getRowPackedCopy()) && ct.frames[hk] == 40 : "hold is a still entry after its key point";
		cap.keyPoints.get(1).holdFrames = 0;
		cap.keyPoints.get(1).annotations = null;

		// per-key-point channel visibility: weights follow the timeline layout
		// [anchor, hold, K1, K2, return], keyed by channel index, not list position
		final MovieConfig vis = new MovieConfig();
		vis.channels.add(new Channel(3, "#ff0000", Normalization.NONE, 0, 100));
		vis.channels.add(new Channel(5, "#00ff00", Normalization.NONE, 0, 100));
		for (int i = 0; i < 3; ++i)
			vis.keyPoints.add(new KeyPoint());
		vis.keyPoints.get(1).setHidden(5, true);
		vis.keyPoints.get(2).setHidden(3, true);
		vis.returnToFirst = true;
		final float[][] vw = vis.buildTimeline().channelWeights;
		assert vw.length == 5 : "one weight set per timeline entry, got " + vw.length;
		assert vw[0][0] == 1 && vw[0][1] == 1 && vw[1][1] == 1 : "key point 0 shows both";
		assert vw[2][0] == 1 && vw[2][1] == 0 : "key point 1 hides channel 5";
		assert vw[3][0] == 0 && vw[3][1] == 1 : "key point 2 hides channel 3";
		assert vw[4][0] == 1 && vw[4][1] == 1 : "the return leg goes back to key point 0's channels";

		// unhiding the last channel drops the list, and visibility survives orientation and a save
		vis.keyPoints.get(1).setHidden(5, false);
		assert vis.keyPoints.get(1).hiddenChannels == null : "empty hidden list should be dropped";
		vis.markOrientationCaptured();
		vis.rotationDegrees = 90;
		vis.applyOrientationToKeyPoints();
		assert vis.keyPoints.get(2).isHidden(3) : "orientation change lost the channel visibility";
		final File visFile = new File(root, "visibility.json");
		vis.save(visFile);
		assert load(visFile).keyPoints.get(2).isHidden(3) : "channel visibility lost on save";
		assert new MovieConfig().channelWeights(vis.keyPoints.get(2)).length == 1 : "single channel default";

		// per-key-point ranges: the source widens to cover them, each key point maps
		// into its 0-255 units, CLAHE channels ignore them, and they survive a save
		final MovieConfig rng = new MovieConfig();
		rng.channels.add(new Channel(2, "#00ffff", Normalization.NONE, 75, 700));
		rng.channels.add(new Channel(0, "#ffcc99", Normalization.CLAHE, 100, 1500));
		for (int i = 0; i < 2; ++i)
			rng.keyPoints.add(new KeyPoint());
		assert java.util.Arrays.equals(rng.channelRanges(rng.keyPoints.get(0)), new float[]{0, 255, 0, 255})
				: "no overrides should leave the full 8-bit range";
		rng.keyPoints.get(0).channelRanges = new java.util.HashMap<>();
		rng.keyPoints.get(0).channelRanges.put(2, new int[]{12, 60});
		rng.keyPoints.get(0).channelRanges.put(0, new int[]{1, 2});
		assert java.util.Arrays.equals(rng.sourceRange(rng.channels.get(0)), new int[]{12, 700}) : "source not widened";
		assert java.util.Arrays.equals(rng.sourceRange(rng.channels.get(1)), new int[]{100, 1500}) : "CLAHE source widened";
		final float[] r0 = rng.channelRanges(rng.keyPoints.get(0));
		final float[] r1 = rng.channelRanges(rng.keyPoints.get(1));
		assert r0[0] == 0 && Math.abs(r0[1] - 255f * 48 / 688) < 1e-3 : "override not mapped: " + r0[1];
		assert Math.abs(r1[0] - 255f * 63 / 688) < 1e-3 && r1[1] == 255 : "own range not mapped: " + r1[0];
		assert r0[2] == 0 && r0[3] == 255 : "CLAHE channel should ignore overrides";
		assert rng.buildTimeline().channelRanges.length == 3 : "one range set per timeline entry";
		final File rngFile = new File(root, "ranges.json");
		rng.save(rngFile);
		assert java.util.Arrays.equals(load(rngFile).keyPoints.get(0).rangeFor(2), new int[]{12, 60}) : "ranges lost on save";

		System.out.println("MovieConfig self-check OK");
	}
}
