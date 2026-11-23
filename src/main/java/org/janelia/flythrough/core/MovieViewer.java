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

import java.awt.Window;
import java.io.IOException;
import java.util.List;

import javax.swing.SwingUtilities;

import org.janelia.flythrough.MovieConfig;

import bdv.cache.SharedQueue;
import bdv.util.BdvFunctions;
import bdv.util.BdvOptions;
import bdv.util.BdvStackSource;
import bdv.util.RandomAccessibleIntervalMipmapSource;
import bdv.viewer.Interpolation;
import bdv.viewer.Source;
import bdv.viewer.ViewerPanel;
import net.imglib2.type.numeric.ARGBType;
import net.imglib2.type.numeric.integer.UnsignedByteType;

/**
 * Builds the {@link RandomAccessibleIntervalMipmapSource} from a
 * {@link MovieConfig} and shows it in a BigDataViewer window, configured
 * identically for interactive navigation and for offscreen rendering.
 */
public final class MovieViewer {

	private MovieViewer() {}

	public static BdvStackSource<?> show(final MovieConfig cfg, final boolean interactive) throws IOException {

		final List<MovieConfig.Channel> channels = cfg.displayChannels();

		final int threads = Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
		final SharedQueue queue = interactive ? new SharedQueue(threads) : null;

		// the first source added fixes the viewer's world; the key points are
		// anchored to it (see ViewTransforms.sourceTransform), and every channel shares it
		BdvStackSource<?> bdv = null;
		// the channels' own ranges, in the units of their (possibly widened) sources
		final float[] base = cfg.channelRanges(new ViewTransforms.KeyPoint());
		for (int i = 0; i < channels.size(); ++i) {
			final MovieConfig.Channel ch = channels.get(i);
			// clipped wide enough for every key point's range override; see MovieConfig.sourceRange
			final int[] range = cfg.sourceRange(ch);
			final RandomAccessibleIntervalMipmapSource<UnsignedByteType> source = MipmapSourceFactory.create(
					cfg, interactive, ch.index, ch.normalizationEnum(), range[0], range[1]);
			final BdvOptions options = BdvOptions.options().numRenderingThreads(threads);
			if (bdv != null)
				options.addTo(bdv);
			bdv = interactive
					? BdvFunctions.show((Source) source.asVolatile(queue), options)
					: BdvFunctions.show(source, options);
			bdv.setColor(new ARGBType(ch.rgb() | 0xff000000));
			bdv.setDisplayRange(base[2 * i], base[2 * i + 1]);
		}

		bdv.getBdvHandle().getViewerPanel().setInterpolation(Interpolation.NLINEAR);
		applyCanvasSize(bdv, cfg.screenWidth, cfg.screenHeight);

		return bdv;
	}

	/**
	 * Name a viewer's window. Several identically titled BigDataViewer windows
	 * cannot be told apart, and a rebuilt viewer comes with a fresh, unnamed
	 * window, so this has to be re-applied after every reload.
	 */
	public static void setWindowTitle(final BdvStackSource<?> bdv, final String title) {
		if (title == null)
			return;
		final Window frame = SwingUtilities.getWindowAncestor(bdv.getBdvHandle().getViewerPanel());
		if (frame instanceof javax.swing.JFrame)
			((javax.swing.JFrame) frame).setTitle(title);
	}

	/**
	 * Size a viewer's canvas, and its window with it, so that the viewer panel
	 * itself ends up exactly {@code width} &times; {@code height} — that is the
	 * area the movie is rendered from, so growing the window by the difference
	 * rather than setting it outright keeps window decorations out of the count.
	 *
	 * <p>Before the window is laid out the panel has no size yet; then there is
	 * nothing to correct for and the window is simply set to the given size.</p>
	 */
	public static void applyCanvasSize(final BdvStackSource<?> bdv, final int width, final int height) {

		final ViewerPanel vp = bdv.getBdvHandle().getViewerPanel();
		vp.setCanvasSize(width, height);

		final Window frame = SwingUtilities.getWindowAncestor(vp);
		if (frame == null)
			return;
		if (vp.getWidth() > 0 && vp.getHeight() > 0)
			frame.setSize(frame.getWidth() - vp.getWidth() + width, frame.getHeight() - vp.getHeight() + height);
		else
			frame.setSize(width, height);
	}
}
