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

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import javax.imageio.ImageIO;

import bdv.cache.CacheControl;
import bdv.viewer.BasicViewerState;
import bdv.viewer.SourceAndConverter;
import bdv.viewer.ViewerPanel;
import bdv.viewer.ViewerState;
import bdv.viewer.animate.SimilarityTransformAnimator;
import bdv.viewer.overlay.ScaleBarOverlayRenderer;
import bdv.viewer.render.MultiResolutionRenderer;
import bdv.viewer.render.PainterThread;
import bdv.viewer.render.RenderTarget;
import bdv.viewer.render.awt.BufferedImageRenderResult;
import org.janelia.flythrough.MovieConfig;
import org.janelia.flythrough.MovieConfig.Timeline;

import ij.process.ColorProcessor;
import net.imglib2.display.ColorConverter;
import net.imglib2.display.RealARGBColorConverter;
import net.imglib2.type.numeric.ARGBType;
import net.imglib2.type.numeric.RealType;
import net.imglib2.realtransform.AffineTransform3D;

/**
 * Offscreen (headless) movie renderer.
 *
 * <p>Ported from {@code Fly4LICONNMovie.recordMovie(...)} and the
 * {@code accel}/{@code Target} helpers from {@code VNCMovie}. Between each pair
 * of keyframes it interpolates a {@link SimilarityTransformAnimator} with an
 * acceleration curve, paints each frame with a {@link MultiResolutionRenderer}
 * into a {@link Target}, draws the scale bar, and writes a PNG.</p>
 *
 * <p>BigDataViewer's multi-box overlay (the volume-extent box in the corner) is
 * deliberately not drawn: it is a navigation aid, so it stays in the interactive
 * viewer but has no place in the rendered movie, its thumbnails, or previews.</p>
 */
public final class MovieRenderer {

	private MovieRenderer() {}

	/** Offscreen render target that just hands back a reusable BufferedImage result. */
	public static class Target implements RenderTarget<BufferedImageRenderResult> {

		public BufferedImageRenderResult renderResult = new BufferedImageRenderResult();

		private final int width;
		private final int height;

		public Target(final int width, final int height) {
			this.width = width;
			this.height = height;
		}

		@Override
		public BufferedImageRenderResult getReusableRenderResult() {
			return renderResult;
		}

		@Override
		public BufferedImageRenderResult createRenderResult() {
			return new BufferedImageRenderResult();
		}

		@Override
		public void setRenderResult(final BufferedImageRenderResult renderResult) {}

		@Override
		public int getWidth() {
			return width;
		}

		@Override
		public int getHeight() {
			return height;
		}
	}

	/** Fraction of the frame height the caption baseline sits below the top edge. */
	private static final float CAPTION_TOP_FRACTION = 0.045f;

	/** Auto font size, as a fraction of the frame height. */
	private static final float CAPTION_HEIGHT_FRACTION = 0.035f;

	/** Widest the caption may run, as a fraction of the frame width. */
	private static final float CAPTION_MAX_WIDTH_FRACTION = 0.92f;

	/**
	 * Draw a color key in the top-right corner: one row per entry, a square of
	 * its color and its name, on a translucent dark panel. Sized from the frame
	 * height, so a 720p layout keeps its proportions at other sizes.
	 */
	public static void drawLegend(final Graphics2D g, final Color[] colors, final String[] texts, final int width, final int height) {
		if (colors == null || colors.length == 0)
			return;
		final double s = height / 720.0;
		final Font font = new Font("Helvetica", Font.BOLD, (int) Math.round(24 * s));
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		g.setFont(font);
		final FontMetrics fm = g.getFontMetrics();
		final int pad = (int) Math.round(14 * s), swatch = (int) Math.round(22 * s), gap = (int) Math.round(12 * s);
		final int row = Math.max(swatch, fm.getHeight()), rowGap = (int) Math.round(8 * s), margin = (int) Math.round(20 * s);
		int textW = 0;
		for (final String t : texts)
			textW = Math.max(textW, fm.stringWidth(t == null ? "" : t));
		final int boxW = pad + swatch + gap + textW + pad;
		final int boxH = pad + colors.length * row + (colors.length - 1) * rowGap + pad;
		final int x0 = width - margin - boxW, y0 = margin;

		g.setColor(new Color(0, 0, 0, 150));
		g.fillRoundRect(x0, y0, boxW, boxH, (int) Math.round(12 * s), (int) Math.round(12 * s));
		for (int i = 0; i < colors.length; ++i) {
			final int y = y0 + pad + i * (row + rowGap);
			g.setColor(colors[i]);
			g.fillRect(x0 + pad, y + (row - swatch) / 2, swatch, swatch);
			g.setColor(Color.WHITE);
			g.drawString(texts[i] == null ? "" : texts[i], x0 + pad + swatch + gap, y + (row - fm.getHeight()) / 2 + fm.getAscent());
		}
	}

	/**
	 * Draw a caption centred across the top of the frame.
	 *
	 * <p>The size is taken from the frame height, then shrunk until the text fits
	 * across the frame — a tall narrow panel (a side-by-side column) would
	 * otherwise run a dataset name off both edges. {@code maxFontSize} caps it;
	 * 0 means auto.</p>
	 *
	 * <p>Drawn white over a black offset copy, so it stays legible over both the
	 * dark background and bright data.</p>
	 */
	public static void drawCaption(
			final Graphics2D g2,
			final String text,
			final int width,
			final int height,
			final int maxFontSize) {

		if (text == null || text.trim().isEmpty())
			return;

		g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

		int size = maxFontSize > 0 ? maxFontSize : Math.round(height * CAPTION_HEIGHT_FRACTION);
		size = Math.max(8, size);
		final int limit = Math.round(width * CAPTION_MAX_WIDTH_FRACTION);
		FontMetrics fm = g2.getFontMetrics(new Font(Font.SANS_SERIF, Font.PLAIN, size));
		while (size > 8 && fm.stringWidth(text) > limit)
			fm = g2.getFontMetrics(new Font(Font.SANS_SERIF, Font.PLAIN, --size));

		g2.setFont(fm.getFont());
		final int x = (width - fm.stringWidth(text)) / 2;
		final int y = Math.round(height * CAPTION_TOP_FRACTION) + fm.getAscent();

		g2.setColor(Color.BLACK);
		g2.drawString(text, x + 1, y + 1);
		g2.setColor(Color.WHITE);
		g2.drawString(text, x, y);
	}

	/** Cosine shape of linear [0,1]. */
	private static double cos(final double x) {
		return 0.5 - 0.5 * Math.cos(Math.PI * x);
	}

	/**
	 * Acceleration function for t in [0,1]:
	 * <pre>
	 *   0  symmetric
	 *   1  slow start
	 *   2  slow end
	 *   3  soft symmetric
	 *   4  soft slow start
	 *   5  soft slow end
	 * </pre>
	 */
	public static double accel(final double t, final int type) {
		switch (type) {
		case 1: // slow start
			return cos(t * t);
		case 2: // slow end
			return 1.0 - cos(Math.pow(1.0 - t, 2));
		case 3: // soft symmetric
			return cos(cos(t));
		case 4: // soft slow start
			return cos(cos(t * t));
		case 5: // soft slow end
			return 1.0 - cos(cos(Math.pow(1.0 - t, 2)));
		default: // symmetric
			return cos(t);
		}
	}

	public static final String[] ACCEL_NAMES = {
			"symmetric", "slow start", "slow end", "soft symmetric", "soft slow start", "soft slow end"
	};

	/** viewer-to-canvas recentring transform: translate so (0,0) lands at the canvas centre. */
	private static AffineTransform3D recentre(final int width, final int height) {
		final AffineTransform3D t = new AffineTransform3D();
		t.set(1, 0, 0, 0.5 * width,
		      0, 1, 0, 0.5 * height,
		      0, 0, 1, 0);
		return t;
	}

	/**
	 * Render the whole movie as a PNG sequence into {@code <moviePath>/images}.
	 *
	 * <p>Frames are rendered concurrently: each worker owns its own render target,
	 * renderer and <em>private copy</em> of the viewer state, so they never touch
	 * the live {@link ViewerPanel}. That matters twice over — mutating the live
	 * state makes the panel repaint the same frame a second time on its own
	 * painter thread, and a shared state could not be driven to two transforms at
	 * once. The image blocks themselves are shared through the source's cache, so
	 * the expensive part (CLAHE on first touch) is computed once and reused.</p>
	 */
	/**
	 * Encode the first {@code frames} PNGs of {@code imagesDir} into
	 * {@code movie.mp4} beside it with ffmpeg. Capped at {@code frames} so stale
	 * frames from a longer earlier render are left out. Warns and leaves the PNGs
	 * if ffmpeg is missing or fails.
	 */
	public static void encode(final File imagesDir, final int fps, final int frames) {
		final File mp4 = new File(imagesDir.getParentFile(), "movie.mp4");
		try {
			final int exit = new ProcessBuilder("ffmpeg", "-y", "-loglevel", "error",
					"-framerate", Integer.toString(Math.max(1, fps)),
					"-i", new File(imagesDir, "img-%04d.png").getPath(),
					"-frames:v", Integer.toString(frames),
					// h.264 in yuv420p needs even dimensions
					"-vf", "pad=ceil(iw/2)*2:ceil(ih/2)*2",
					"-c:v", "libx264", "-pix_fmt", "yuv420p", mp4.getPath())
					.inheritIO().start().waitFor();
			System.out.println(exit == 0 ? "Wrote " + mp4 : "warning: ffmpeg exited with " + exit + ", frames are in " + imagesDir);
		} catch (final IOException e) {
			System.out.println("warning: could not run ffmpeg (" + e.getMessage() + "), frames are in " + imagesDir);
		} catch (final InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	public static void recordMovie(
			final ViewerPanel viewer,
			final MovieConfig cfg,
			final Timeline tl) throws IOException {

		final int width = cfg.screenWidth;
		final int height = cfg.screenHeight;

		// write the PNG frames into an "images" subfolder so they stay separate
		// from movie-config.json (which lives at the top of the movie dir)
		final File imagesDir = new File(cfg.moviePath, "images");
		imagesDir.mkdirs();

		final AffineTransform3D recentre = recentre(width, height);

		// keyframes are stored as source->screen; convert to world->screen for THIS
		// viewer's source placement so framing matches the interactive capture.
		final AffineTransform3D[] world = toWorldTransforms(viewer, tl.transforms);

		/* count frame index up to firstTransformIndex */
		int start = 0;
		for (int k = 0; k < tl.firstTransformIndex; ++k)
			start += tl.frames[k];

		// Work out every frame's transform up front, on one thread: the animator is
		// stateful, and this is microseconds of work next to rendering.
		final AffineTransform3D[] perFrame = new AffineTransform3D[start + tl.totalFrames()];
		final float[][] perFrameWeights = new float[perFrame.length][];
		final float[][] perFrameRanges = new float[perFrame.length][];
		int i = start;
		for (int k = tl.firstTransformIndex; k < tl.transforms.length; ++k) {
			final SimilarityTransformAnimator animator = new SimilarityTransformAnimator(
					world[k - 1],
					world[k],
					width / 2.0,
					height / 2.0,
					0);

			for (int d = 0; d < tl.frames[k]; ++d) {
				// one eased t drives both the camera and any channel fade
				final double t = accel((double) d / (double) tl.frames[k], tl.accel[k]);
				final AffineTransform3D tkd = animator.get(t);
				tkd.preConcatenate(recentre.inverse());
				tkd.preConcatenate(recentre);
				if (tl.channelWeights != null)
					perFrameWeights[i] = lerp(tl.channelWeights[k - 1], tl.channelWeights[k], t);
				if (tl.channelRanges != null)
					perFrameRanges[i] = lerp(tl.channelRanges[k - 1], tl.channelRanges[k], t);
				perFrame[i++] = tkd;
			}
		}

		final int firstFrame = start;
		final int total = perFrame.length - firstFrame;

		final int cores = Runtime.getRuntime().availableProcessors();
		final int workers = Math.max(1, Math.min(
				cfg.renderThreads > 0 ? cfg.renderThreads : Math.max(1, cores / 4), total));
		// split the cores between the workers rather than giving each the full count,
		// which would oversubscribe by the number of frames in flight
		final int threadsPerFrame = Math.max(1, cores / workers);
		System.out.println("Rendering " + total + " frames, "
				+ workers + " at a time (" + threadsPerFrame + " threads each)");

		final ThreadLocal<Worker> worker = ThreadLocal.withInitial(
				() -> new Worker(viewer, width, height, threadsPerFrame));
		final ExecutorService pool = Executors.newFixedThreadPool(workers);
		final AtomicInteger done = new AtomicInteger();
		final List<Future<?>> futures = new ArrayList<>();

		try {
			for (int f = firstFrame; f < perFrame.length; ++f) {
				final int frame = f;
				futures.add(pool.submit(() -> {
					final Worker w = worker.get();
					final BufferedImage bi = w.paint(perFrame[frame], perFrameWeights[frame], perFrameRanges[frame], width, height);

					if (tl.annotations != null && frame < tl.annotations.length && tl.annotations[frame] != null) {
						final Graphics2D ag = bi.createGraphics();
						Annotation.drawAll(ag, tl.annotations[frame], width, height,
								tl.labelOpacity[frame], tl.shadeOpacity[frame], toLayout(perFrame, frame, tl.annotationAnchor[frame]));
						ag.dispose();
					}
					if (tl.captions != null && frame < tl.captions.length) {
						final Graphics2D cg = bi.createGraphics();
						drawCaption(cg, tl.captions[frame], width, height,
								tl.captionFontSizes != null && frame < tl.captionFontSizes.length
										? tl.captionFontSizes[frame] : 0);
						cg.dispose();
					}

					if (tl.legendShown != null && frame < tl.legendShown.length && tl.legendShown[frame]) {
						final Graphics2D lg = bi.createGraphics();
						drawLegend(lg, tl.legendColors, tl.legendTexts, width, height);
						lg.dispose();
					}
					ImageIO.write(bi, "png", new File(imagesDir, String.format("img-%04d.png", frame)));
					final int n = done.incrementAndGet();
					if (n % 25 == 0 || n == total)
						System.out.println("  " + n + " / " + total + " frames");
					return null;
				}));
			}
			for (final Future<?> future : futures)
				future.get();
		} catch (final InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("render interrupted", e);
		} catch (final ExecutionException e) {
			throw new IOException("frame render failed: " + e.getCause(), e.getCause());
		} finally {
			pool.shutdownNow();
		}
	}

	/**
	 * This frame's pixels to the pixels of the anchor frame's view, in the plane
	 * on screen: through world space, from one camera to the other. Null when the
	 * anchor is missing or is this frame (nothing to map).
	 */
	private static java.awt.geom.AffineTransform toLayout(final AffineTransform3D[] perFrame, final int frame, final int anchor) {
		if (anchor < 0 || anchor == frame || anchor >= perFrame.length || perFrame[anchor] == null)
			return null;
		final AffineTransform3D m = perFrame[anchor].copy().concatenate(perFrame[frame].inverse());
		return new java.awt.geom.AffineTransform(m.get(0, 0), m.get(1, 0), m.get(0, 1), m.get(1, 1), m.get(0, 3), m.get(1, 3));
	}

	private static float[] lerp(final float[] a, final float[] b, final double t) {
		final float[] w = new float[Math.min(a.length, b.length)];
		for (int c = 0; c < w.length; ++c)
			w[c] = (float) (a[c] + (b[c] - a[c]) * t);
		return w;
	}

	/**
	 * Everything one rendering thread needs of its own. The source — and so the
	 * cache of computed blocks — is shared; only the per-frame scratch is not.
	 *
	 * <p>That includes the color converters: a channel is faded by dimming its
	 * color, and the viewer's own converters are shared with the live window
	 * and every other worker, so each worker draws through copies.</p>
	 */
	private static final class Worker {

		private final Target target;
		private final MultiResolutionRenderer renderer;
		private final ScaleBarOverlayRenderer scalebar = new ScaleBarOverlayRenderer();
		private final ViewerState state;
		/** The state's sources, in channel order, with this worker's converter and full color for each (null where it cannot be faded). */
		private final List<SourceAndConverter<?>> sources = new ArrayList<>();
		private final List<ColorConverter> converters = new ArrayList<>();
		private final List<ARGBType> colors = new ArrayList<>();

		Worker(final ViewerPanel viewer, final int width, final int height, final int threads) {
			this.target = new Target(width, height);
			this.renderer = newRenderer(target, threads);
			// a private copy: driving the live panel's state would repaint the window
			this.state = new BasicViewerState(viewer.state());

			final SourceAndConverter<?> current = state.getCurrentSource();
			final List<SourceAndConverter<?>> originals = new ArrayList<>(state.getSources());
			state.clearSources();
			for (final SourceAndConverter<?> sac : originals) {
				final SourceAndConverter<?> own = withOwnConverter(sac);
				state.addSource(own);
				state.setSourceActive(own, true);
				// the scale bar reads its voxel size from the current source
				if (sac == current)
					state.setCurrentSource(own);
				sources.add(own);
				final boolean fadeable = own != sac;
				converters.add(fadeable ? (ColorConverter) own.getConverter() : null);
				colors.add(fadeable ? ((ColorConverter) sac.getConverter()).getColor().copy() : null);
			}
		}

		@SuppressWarnings({"unchecked", "rawtypes"})
		private static SourceAndConverter<?> withOwnConverter(final SourceAndConverter sac) {
			if (!(sac.getConverter() instanceof ColorConverter) || !(sac.getSpimSource().getType() instanceof RealType))
				return sac;
			final ColorConverter shared = (ColorConverter) sac.getConverter();
			final RealARGBColorConverter own = RealARGBColorConverter.create(
					(RealType) sac.getSpimSource().getType(), shared.getMin(), shared.getMax());
			own.setColor(shared.getColor().copy());
			return new SourceAndConverter(sac.getSpimSource(), own);
		}

		/**
		 * Scale each channel's color by its weight (null: full strength) and set its
		 * display range from {@code ranges} ({@code {lo0, hi0, …}}; null: leave the viewer's).
		 */
		private void weigh(final float[] weights, final float[] ranges) {
			for (int c = 0; c < sources.size(); ++c) {
				final float w = weights == null || c >= weights.length ? 1 : Math.max(0, Math.min(1, weights[c]));
				state.setSourceActive(sources.get(c), w > 0);
				final ColorConverter conv = converters.get(c);
				if (conv == null)
					continue;
				if (ranges != null && 2 * c + 1 < ranges.length) {
					conv.setMin(ranges[2 * c]);
					conv.setMax(ranges[2 * c + 1]);
				}
				final int rgb = colors.get(c).get();
				conv.setColor(new ARGBType(ARGBType.rgba(
						Math.round(ARGBType.red(rgb) * w),
						Math.round(ARGBType.green(rgb) * w),
						Math.round(ARGBType.blue(rgb) * w),
						ARGBType.alpha(rgb))));
			}
		}

		BufferedImage paint(final AffineTransform3D tkd, final float[] weights, final float[] ranges, final int width, final int height) {
			weigh(weights, ranges);
			state.setViewerTransform(tkd);
			renderer.requestRepaint();
			renderer.paint(state);

			final BufferedImage bi = target.renderResult.getBufferedImage();
			final ColorProcessor ip = new ColorProcessor(bi);
			final Graphics2D g2 = bi.createGraphics();
			g2.drawImage(ip.createImage(), 0, 0, null);

			g2.setClip(0, 0, width, height);
			scalebar.setViewerState(state);
			scalebar.paint(g2);
			g2.dispose();
			return bi;
		}
	}

	/**
	 * Render a single frame at one keyframe (for verify-window thumbnails), using
	 * the same offscreen path as {@link #recordMovie} so the preview matches output.
	 *
	 * <p>Backed by a <em>non-volatile</em> source, {@link MultiResolutionRenderer#paint}
	 * renders synchronously and completely in a single call (as in the hot-knife
	 * Fly4/Retina movie classes), so we paint once — no repaint loop.</p>
	 */
	public static BufferedImage renderSingleFrame(
			final ViewerPanel viewer,
			final int width,
			final int height,
			final AffineTransform3D keyTransform) {

		return renderSingleFrame(viewer, width, height, keyTransform, null, 0, null, null);
	}

	/**
	 * As above, with the caption that is in force at this key point drawn on and
	 * the channels it hides left out.
	 *
	 * @param channelWeights from {@link MovieConfig#channelWeights}; null shows every channel
	 * @param channelRanges from {@link MovieConfig#channelRanges}; null keeps the viewer's display ranges
	 */
	public static BufferedImage renderSingleFrame(
			final ViewerPanel viewer,
			final int width,
			final int height,
			final AffineTransform3D keyTransform,
			final String caption,
			final int captionFontSize,
			final float[] channelWeights,
			final float[] channelRanges) {

		final AffineTransform3D recentre = recentre(width, height);
		final Worker worker = new Worker(viewer, width, height, Runtime.getRuntime().availableProcessors());

		// keyframe is source->screen; convert to world->screen for this viewer's source
		final AffineTransform3D world = toWorld(viewer, keyTransform);

		// route the keyframe through the animator centring, exactly like a movie frame
		final AffineTransform3D tkd = new SimilarityTransformAnimator(world, world, width / 2.0, height / 2.0, 0).get(0);
		tkd.preConcatenate(recentre.inverse());
		tkd.preConcatenate(recentre);

		final BufferedImage bi = worker.paint(tkd, channelWeights, channelRanges, width, height);
		final Graphics2D cg = bi.createGraphics();
		drawCaption(cg, caption, width, height, captionFontSize);
		cg.dispose();
		return bi;
	}

	/** Read the level-0 source transform of the viewer's first source (identity if unavailable). */
	private static AffineTransform3D sourceTransform(final ViewerPanel viewer) {
		final AffineTransform3D t = new AffineTransform3D();
		try {
			viewer.state().getSources().get(0).getSpimSource().getSourceTransform(0, 0, t);
		} catch (final Exception e) {
			// leave identity
		}
		return t;
	}

	/** Convert a stored source&rarr;screen keyframe to a world&rarr;screen viewer transform. */
	private static AffineTransform3D toWorld(final ViewerPanel viewer, final AffineTransform3D sourceToScreen) {
		return sourceToScreen.copy().concatenate(sourceTransform(viewer).inverse());
	}

	private static AffineTransform3D[] toWorldTransforms(final ViewerPanel viewer, final AffineTransform3D[] sourceToScreen) {
		final AffineTransform3D inv = sourceTransform(viewer).inverse();
		final AffineTransform3D[] out = new AffineTransform3D[sourceToScreen.length];
		for (int k = 0; k < out.length; ++k)
			out[k] = sourceToScreen[k] == null ? null : sourceToScreen[k].copy().concatenate(inv);
		return out;
	}

	private static MultiResolutionRenderer newRenderer(final Target target, final int threads) {
		return new MultiResolutionRenderer(
				target,
				new PainterThread(null),
				new double[]{1.0},
				0L,
				threads,
				null,
				false,
				new CacheControl.Dummy());
	}
}
