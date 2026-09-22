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
package org.janelia.flythrough.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.janelia.flythrough.MovieConfig;
import org.janelia.saalfeldlab.n5.N5Reader;
import org.janelia.saalfeldlab.n5.imglib2.N5Utils;
import org.janelia.saalfeldlab.n5.universe.N5Factory;

import net.imglib2.RandomAccessibleInterval;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.view.Views;

/**
 * Starting values read from the data itself, so a new movie opens somewhere
 * usable instead of at arbitrary constants.
 *
 * <ul>
 *   <li><b>Canvas size</b> from the level-0 X:Y aspect ratio, so the movie frame
 *       matches the shape of the volume rather than a fixed 4:3. Several panels
 *       can additionally be made to share a width and/or a height; see
 *       {@link #canvasesFor}.</li>
 *   <li><b>Histogram clip range</b> by the same rule Fiji's
 *       <i>Brightness/Contrast &rarr; Auto</i> uses, so 16-bit data is not
 *       flattened by the full 0&ndash;65535 range.</li>
 * </ul>
 */
public final class DatasetDefaults {

	private DatasetDefaults() {}

	/** Longest side of an auto-sized movie canvas, in pixels. */
	public static final int TARGET_LONGEST_SIDE = 1024;

	/** ImageJ {@code ContrastAdjuster.AUTO_THRESHOLD}: 1/5000 of the pixels. */
	private static final int AUTO_THRESHOLD = 5000;

	/** Most voxels the histogram is sampled from, per axis, at the coarsest level. */
	private static final long[] SAMPLE_CAP = {256, 256, 128};

	/** What a probe of one dataset found. */
	public static class Probe {
		/** Level-0 spatial dimensions, X, Y, Z. */
		public final long[] dims;
		/** Auto clip range, or null for data that is not 16-bit (nothing to clip). */
		public final int[] clipRange;

		Probe(final long[] dims, final int[] clipRange) {
			this.dims = dims;
			this.clipRange = clipRange;
		}

		/** Level-0 X:Y aspect ratio, 1.0 if the dimensions are unusable. */
		public double aspect() {
			return dims[0] > 0 && dims[1] > 0 ? dims[0] / (double) dims[1] : 1.0;
		}

		/**
		 * The aspect the volume presents once turned, which is what the canvas has
		 * to match — a 90&deg; rotation swaps a landscape volume to portrait.
		 */
		public double aspect(final double rotationDegrees) {
			if (dims[0] <= 0 || dims[1] <= 0)
				return 1.0;
			return ViewTransforms.rotatedAspect(dims[0], dims[1], rotationDegrees);
		}
	}

	/**
	 * True if the clip range is still the full 16-bit span, i.e. nobody has chosen
	 * one. The same convention as a screen size of 0: untouched means auto.
	 */
	private static boolean untouchedClipRange(final MovieConfig cfg) {
		return cfg.histogramMin == 0 && cfg.histogramMax == 65535;
	}

	/** Number of {@code <prefix>0, <prefix>1, …} scale levels under a group, capped at 8. */
	public static int numScales(final N5Reader n5, final String group, final String prefix) {
		int n = 0;
		while (n < 8 && n5.datasetExists(group + "/" + prefix + n))
			++n;
		return n;
	}

	/**
	 * Read the level-0 dimensions and, for 16-bit data, an auto clip range.
	 *
	 * <p>The histogram is taken from a centred box of the <em>coarsest</em> scale
	 * level: a few blocks rather than the whole volume, and centred because the
	 * edges of a fused volume are usually empty.</p>
	 */
	@SuppressWarnings("unchecked")
	public static Probe probe(final String n5Path, final String n5Group, final String scalePrefix) throws IOException {

		final N5Reader n5 = new N5Factory().openReader(n5Path);
		final int levels = numScales(n5, n5Group, scalePrefix);
		if (levels == 0)
			throw new IOException("No scale datasets found under " + n5Path + " : " + n5Group + "/" + scalePrefix + "0..");

		final long[] full = n5.getDatasetAttributes(n5Group + "/" + scalePrefix + "0").getDimensions();
		final long[] dims = {dim(full, 0), dim(full, 1), dim(full, 2)};

		RandomAccessibleInterval<?> img = N5Utils.open(n5, n5Group + "/" + scalePrefix + (levels - 1));
		while (img.numDimensions() > 3)
			img = Views.hyperSlice(img, img.numDimensions() - 1, 0);

		if (!(Views.iterable(img).firstElement() instanceof UnsignedShortType))
			return new Probe(dims, null); // 8-bit: the clip range is not used

		final long[] min = new long[img.numDimensions()];
		final long[] max = new long[img.numDimensions()];
		for (int d = 0; d < img.numDimensions(); ++d) {
			final long take = Math.min(img.dimension(d), d < SAMPLE_CAP.length ? SAMPLE_CAP[d] : 1);
			min[d] = img.min(d) + (img.dimension(d) - take) / 2;
			max[d] = min[d] + take - 1;
		}

		final long[] histogram = new long[1 << 16];
		long count = 0;
		for (final UnsignedShortType t : Views.iterable(
				Views.interval((RandomAccessibleInterval<UnsignedShortType>) img, min, max))) {
			++histogram[t.get()];
			++count;
		}
		return new Probe(dims, autoClipRange(histogram, count));
	}

	private static long dim(final long[] dims, final int d) {
		return d < dims.length ? dims[d] : 1;
	}

	/**
	 * Fiji's <i>Brightness/Contrast &rarr; Auto</i>, applied to a full 16-bit
	 * histogram.
	 *
	 * <p>ImageJ rebins to 256 before thresholding, and its cutoffs are calibrated
	 * for that bin count, so this rebins the same way. Bins holding more than a
	 * tenth of the pixels are ignored, which is what stops a large flat background
	 * from anchoring the range at 0.</p>
	 *
	 * @return {@code {min, max}}, or the full data range if the thresholds find nothing
	 */
	public static int[] autoClipRange(final long[] histogram, final long count) {

		int lo = 0;
		while (lo < histogram.length - 1 && histogram[lo] == 0)
			++lo;
		int hi = histogram.length - 1;
		while (hi > 0 && histogram[hi] == 0)
			--hi;
		if (hi <= lo || count <= 0)
			return new int[]{0, histogram.length - 1};

		final double binWidth = (hi - lo + 1) / 256.0;
		final long[] bins = new long[256];
		for (int v = lo; v <= hi; ++v)
			if (histogram[v] != 0)
				bins[Math.min(255, (int) ((v - lo) / binWidth))] += histogram[v];

		final long threshold = count / AUTO_THRESHOLD;
		final long limit = count / 10;

		int i = -1;
		boolean found = false;
		do {
			++i;
			final long c = bins[i] > limit ? 0 : bins[i];
			found = c > threshold;
		} while (!found && i < 255);
		final int binMin = i;

		i = 256;
		do {
			--i;
			final long c = bins[i] > limit ? 0 : bins[i];
			found = c > threshold;
		} while (!found && i > 0);
		final int binMax = i;

		if (binMax <= binMin)
			return new int[]{lo, hi};
		return new int[]{
				(int) Math.round(lo + binMin * binWidth),
				Math.min(hi, (int) Math.round(lo + (binMax + 1) * binWidth) - 1)};
	}

	/**
	 * Canvas sizes for a set of panels, given their X:Y aspect ratios.
	 *
	 * <p>Each panel's standalone canvas — its own aspect at
	 * {@link #TARGET_LONGEST_SIDE} on the longest side — is the baseline. The two
	 * flags then decide how much the panels are made to agree:</p>
	 *
	 * <ul>
	 *   <li>neither: every panel keeps its own canvas;</li>
	 *   <li>{@code fixHeight}: one common height (the mean of the standalone
	 *       heights), each width following from that panel's own aspect;</li>
	 *   <li>{@code fixWidth}: one common width, heights following;</li>
	 *   <li>both: one common canvas, the mean of the standalone sizes.</li>
	 * </ul>
	 *
	 * <p>All sides come out even, as h.264 needs.</p>
	 */
	public static int[][] canvasesFor(final double[] aspects, final boolean fixWidth, final boolean fixHeight) {

		final int[][] own = new int[aspects.length][];
		for (int i = 0; i < aspects.length; ++i)
			own[i] = canvasFor(aspects[i]);
		if (!fixWidth && !fixHeight)
			return own;

		final int meanWidth = meanEven(own, 0);
		final int meanHeight = meanEven(own, 1);

		final int[][] out = new int[aspects.length][];
		for (int i = 0; i < aspects.length; ++i) {
			final double a = aspects[i] > 0 && !Double.isInfinite(aspects[i]) ? aspects[i] : 1.0;
			if (fixWidth && fixHeight)
				out[i] = new int[]{meanWidth, meanHeight};
			else if (fixHeight)
				out[i] = new int[]{even((int) Math.round(meanHeight * a)), meanHeight};
			else
				out[i] = new int[]{meanWidth, even((int) Math.round(meanWidth / a))};
		}
		return out;
	}

	private static int meanEven(final int[][] canvases, final int axis) {
		long sum = 0;
		for (final int[] c : canvases)
			sum += c[axis];
		return even((int) Math.round(sum / (double) canvases.length));
	}

	/** A canvas of the given X:Y aspect whose longest side is {@link #TARGET_LONGEST_SIDE}. */
	public static int[] canvasFor(final double aspect) {
		final double a = aspect > 0 && !Double.isInfinite(aspect) ? aspect : 1.0;
		final int w = a >= 1.0 ? TARGET_LONGEST_SIDE : (int) Math.round(TARGET_LONGEST_SIDE * a);
		final int h = a >= 1.0 ? (int) Math.round(TARGET_LONGEST_SIDE / a) : TARGET_LONGEST_SIDE;
		return new int[]{even(w), even(h)};
	}

	private static int even(final int v) {
		final int atLeast2 = Math.max(2, v);
		return atLeast2 + (atLeast2 & 1);
	}

	/**
	 * Fill in whatever a config left to be auto-detected: a screen size of 0 (the
	 * setup form's blank) and, for 16-bit data, the clip range.
	 *
	 * <p>Panels given an explicit size keep it; only the auto-sized ones are laid
	 * out together, by {@link #canvasesFor}. Clip ranges stay per panel, since
	 * each volume has its own intensities, and a range that has already been
	 * chosen is left alone — that is what makes this safe to run when editing a
	 * saved config.</p>
	 */
	public static void apply(final List<MovieConfig> cfgs, final boolean fixWidth, final boolean fixHeight)
			throws IOException {

		final List<MovieConfig> autoSized = new ArrayList<>();
		final List<Double> aspects = new ArrayList<>();

		for (final MovieConfig cfg : cfgs) {
			final boolean wantSize = cfg.screenWidth <= 0 || cfg.screenHeight <= 0;
			final boolean wantIntensity = untouchedClipRange(cfg);
			if (!wantSize && !wantIntensity)
				continue;

			final Probe p = probe(cfg.dataPath, cfg.dataGroup, cfg.scalePrefix);
			if (wantIntensity && p.clipRange != null) {
				cfg.histogramMin = p.clipRange[0];
				cfg.histogramMax = p.clipRange[1];
				System.out.println("Auto clip range for " + cfg.dataPath + ": ["
						+ cfg.histogramMin + ", " + cfg.histogramMax + "]");
			}
			if (wantSize) {
				autoSized.add(cfg);
				aspects.add(p.aspect(cfg.rotationDegrees));
			}
		}
		if (autoSized.isEmpty())
			return;

		final double[] a = new double[aspects.size()];
		for (int i = 0; i < a.length; ++i)
			a[i] = aspects.get(i);

		final int[][] canvases = canvasesFor(a, fixWidth, fixHeight);
		for (int i = 0; i < canvases.length; ++i) {
			autoSized.get(i).screenWidth = canvases[i][0];
			autoSized.get(i).screenHeight = canvases[i][1];
			System.out.println("Auto canvas for " + autoSized.get(i).dataPath + ": "
					+ canvases[i][0] + " × " + canvases[i][1]);
		}
	}

	/** Self-check: {@code java -ea -cp … org.janelia.flythrough.core.DatasetDefaults} */
	public static void main(final String... args) {

		// aspect -> canvas, longest side pinned, both sides even
		assert java.util.Arrays.equals(canvasFor(1.0), new int[]{1024, 1024}) : "square";
		final int[] wide = canvasFor(2.0);
		assert wide[0] == 1024 && wide[1] == 512 : "2:1 -> " + wide[0] + "x" + wide[1];
		final int[] tall = canvasFor(0.5);
		assert tall[0] == 512 && tall[1] == 1024 : "1:2 -> " + tall[0] + "x" + tall[1];
		for (final double a : new double[]{0.3, 0.77, 1.0, 1.333, 3.7}) {
			final int[] c = canvasFor(a);
			assert (c[0] & 1) == 0 && (c[1] & 1) == 0 : "odd canvas for aspect " + a;
			assert Math.max(c[0], c[1]) == TARGET_LONGEST_SIDE : "longest side wrong for aspect " + a;
		}
		assert canvasFor(0)[0] > 0 && canvasFor(Double.POSITIVE_INFINITY)[0] > 0 : "degenerate aspect";

		// two panels, 2:1 and 1:2, under each combination of the fix flags
		final double[] aspects = {2.0, 0.5};

		int[][] c = canvasesFor(aspects, false, false);
		assert c[0][0] == 1024 && c[0][1] == 512 : "own size, panel 0";
		assert c[1][0] == 512 && c[1][1] == 1024 : "own size, panel 1";

		c = canvasesFor(aspects, false, true);
		assert c[0][1] == c[1][1] : "fixHeight did not equalise heights";
		assert c[0][0] != c[1][0] : "fixHeight should leave widths following the aspects";
		assert c[0][0] == 2 * c[0][1] && c[1][1] == 2 * c[1][0] : "fixHeight broke an aspect ratio";

        c = canvasesFor(aspects, true, false);
		assert c[0][0] == c[1][0] : "fixWidth did not equalise widths";
		assert c[0][1] != c[1][1] : "fixWidth should leave heights following the aspects";
		assert c[1][1] == 2 * c[1][0] && c[0][0] == 2 * c[0][1] : "fixWidth broke an aspect ratio";

		c = canvasesFor(aspects, true, true);
		assert c[0][0] == c[1][0] && c[0][1] == c[1][1] : "both fixed should give one canvas";
		assert c[0][0] == 768 && c[0][1] == 768 : "both fixed should average: " + c[0][0] + "x" + c[0][1];

		for (final boolean fw : new boolean[]{false, true})
			for (final boolean fh : new boolean[]{false, true})
				for (final int[] x : canvasesFor(new double[]{1.7, 0.3, 1.0}, fw, fh))
					assert (x[0] & 1) == 0 && (x[1] & 1) == 0 && x[0] > 0 && x[1] > 0
							: "bad canvas " + x[0] + "x" + x[1] + " for " + fw + "/" + fh;

		// a big dark background plus a bright signal: the background must not anchor
		// the range at 0, the way ImageJ's limit rule prevents
		final long[] h = new long[1 << 16];
		h[0] = 900_000;                      // background, over the 1/10 limit
		for (int v = 4000; v <= 6000; ++v)
			h[v] = 50;                       // signal
		long count = 900_000 + 2001L * 50;
		int[] range = autoClipRange(h, count);
		assert range[0] > 1000 : "background dragged the min down to " + range[0];
		assert range[1] >= 5500 && range[1] <= 6600 : "max off the signal: " + range[1];

		// flat data has no range to find: fall back to the data extent
		final long[] flat = new long[1 << 16];
		flat[1234] = 1000;
		range = autoClipRange(flat, 1000);
		assert range[0] <= 1234 && range[1] >= 1234 : "single-value data excluded itself";

		// empty histogram must not throw or return something inverted
		range = autoClipRange(new long[1 << 16], 0);
		assert range[0] < range[1] : "empty histogram gave " + range[0] + ".." + range[1];

		System.out.println("DatasetDefaults self-check OK");
	}
}
