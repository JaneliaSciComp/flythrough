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

import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.imageio.ImageIO;
import javax.swing.JComponent;

/**
 * Multi-volume movies: lay the PNG sequences of several independently authored
 * {@link org.janelia.flythrough.MovieConfig}s side by side into a single
 * sequence.
 *
 * <p>The panels are fully independent movies — own dataset, own key points, own
 * timing, own canvas size — so the only thing that couples them is the frame
 * index. They are laid out in a grid of {@code columns}, filled in reading
 * order, and sequences of unequal length hold their last frame.</p>
 */
public final class MultiMovie {

	private MultiMovie() {}

	/**
	 * Lay images out in a grid of {@code columns}, filled in reading order: panel
	 * 0 top-left, then right, wrapping to the next row.
	 *
	 * <p>Panels may be any size. Each column is as wide as its widest panel and
	 * each row as tall as its tallest, and every panel is centred in its cell, so
	 * mismatched panels are letterboxed with black rather than stretched.</p>
	 */
	public static BufferedImage tile(final List<BufferedImage> panels, final int columns) {

		final int n = panels.size();
		if (n == 0)
			return new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
		final int cols = Math.max(1, Math.min(columns, n));
		final int rows = rows(n, cols);

		// a column is as wide as its widest panel, a row as tall as its tallest
		final int[] colWidth = new int[cols];
		final int[] rowHeight = new int[rows];
		for (int i = 0; i < n; ++i) {
			colWidth[i % cols] = Math.max(colWidth[i % cols], panels.get(i).getWidth());
			rowHeight[i / cols] = Math.max(rowHeight[i / cols], panels.get(i).getHeight());
		}

		final int[] colX = new int[cols];
		final int[] rowY = new int[rows];
		int w = 0;
		for (int c = 0; c < cols; ++c) {
			colX[c] = w;
			w += colWidth[c];
		}
		int h = 0;
		for (int r = 0; r < rows; ++r) {
			rowY[r] = h;
			h += rowHeight[r];
		}

		// h.264 with yuv420p rejects odd dimensions, and arbitrary panel sizes hit
		// that easily; pad to even so the frames stay encodable.
		w += w & 1;
		h += h & 1;

		final BufferedImage out = new BufferedImage(Math.max(1, w), Math.max(1, h), BufferedImage.TYPE_INT_RGB);
		final Graphics2D g = out.createGraphics();
		for (int i = 0; i < n; ++i) {
			final int c = i % cols;
			final int r = i / cols;
			final BufferedImage p = panels.get(i);
			g.drawImage(p,
					colX[c] + (colWidth[c] - p.getWidth()) / 2,
					rowY[r] + (rowHeight[r] - p.getHeight()) / 2,
					null);
		}
		g.dispose();
		return out;
	}

	/** Rows needed to hold {@code n} panels in {@code columns} columns. */
	public static int rows(final int n, final int columns) {
		final int cols = Math.max(1, columns);
		return Math.max(1, (n + cols - 1) / cols);
	}

	/**
	 * Check an explicit {@code rows} &times; {@code columns} layout against the
	 * panel count and return the column count, which is all {@link #tile} needs —
	 * the rows follow from it. Spare cells at the end are simply not drawn.
	 *
	 * @throws IllegalArgumentException if the grid is degenerate or too small,
	 *         with a message fit to show the user
	 */
	public static int checkGrid(final int rows, final int columns, final int n) {
		if (rows < 1 || columns < 1)
			throw new IllegalArgumentException("Rows and columns must both be at least 1.");
		if (rows * columns < n)
			throw new IllegalArgumentException(rows + " × " + columns + " is only " + (rows * columns)
					+ " cells, but there are " + n + " panels.");
		return columns;
	}

	/** Scale down to at most {@code maxWidth}, preserving aspect; returned as-is if it already fits. */
	public static BufferedImage fit(final BufferedImage src, final int maxWidth) {
		if (src.getWidth() <= maxWidth)
			return src;
		final int h = Math.max(1, Math.round(src.getHeight() * (float) maxWidth / src.getWidth()));
		final BufferedImage dst = new BufferedImage(maxWidth, h, BufferedImage.TYPE_INT_RGB);
		final Graphics2D g = dst.createGraphics();
		g.drawImage(src.getScaledInstance(maxWidth, h, Image.SCALE_SMOOTH), 0, 0, null);
		g.dispose();
		return dst;
	}

	/**
	 * Grab what a live component is currently showing. Used to compare the
	 * interactive viewers while intensity is being tuned: it costs nothing and
	 * shows exactly the pixels on screen, which is what a brightness/contrast
	 * match is judged on. Must be called on the EDT.
	 */
	public static BufferedImage snapshot(final JComponent c) {
		final BufferedImage img = new BufferedImage(
				Math.max(1, c.getWidth()), Math.max(1, c.getHeight()), BufferedImage.TYPE_INT_RGB);
		final Graphics2D g = img.createGraphics();
		c.paint(g);
		g.dispose();
		return img;
	}

	/** The {@code img-*.png} frames of one render, in order. */
	private static File[] frames(final File imagesDir) {
		final File[] f = imagesDir.listFiles((d, n) -> n.startsWith("img-") && n.endsWith(".png"));
		if (f == null || f.length == 0)
			throw new IllegalArgumentException("no img-*.png frames in " + imagesDir);
		Arrays.sort(f);
		return f;
	}

	/**
	 * Tile the PNG sequences of {@code imageDirs} into {@code outDir} as
	 * {@code img-0000.png}, … The output is as long as the longest input; shorter
	 * panels freeze on their last frame. Returns the number of frames written.
	 */
	public static int compose(final List<File> imageDirs, final File outDir, final int columns) throws IOException {

		final List<File[]> seqs = new ArrayList<>();
		int n = 0;
		for (final File d : imageDirs) {
			final File[] s = frames(d);
			seqs.add(s);
			n = Math.max(n, s.length);
		}
		for (int p = 0; p < seqs.size(); ++p)
			if (seqs.get(p).length != n)
				System.out.println("warning: " + imageDirs.get(p) + " has " + seqs.get(p).length
						+ " frames, holding its last frame to reach " + n);

		outDir.mkdirs();
		for (int i = 0; i < n; ++i) {
			final List<BufferedImage> panels = new ArrayList<>();
			for (final File[] s : seqs)
				panels.add(ImageIO.read(s[Math.min(i, s.length - 1)]));
			final File out = new File(outDir, String.format("img-%04d.png", i));
			ImageIO.write(tile(panels, columns), "png", out);
			System.out.println(out);
		}
		return n;
	}

	/** Self-check: {@code java -ea -cp … org.janelia.flythrough.core.MultiMovie} */
	public static void main(final String... args) throws IOException {

		assert rows(3, 2) == 2 && rows(4, 2) == 2 && rows(5, 2) == 3 && rows(3, 3) == 1;
		assert checkGrid(2, 3, 5) == 3 && checkGrid(2, 2, 4) == 2 && checkGrid(3, 3, 1) == 3;
		assert thrown(() -> checkGrid(2, 2, 5)) : "5 panels must not fit a 2x2 grid";
		assert thrown(() -> checkGrid(0, 2, 1)) : "0 rows must be rejected";
		assert thrown(() -> checkGrid(2, 0, 1)) : "0 columns must be rejected";

		// one row: widths add up, tallest sets the height, short panel centred
		final BufferedImage a = solid(4, 6, 0xff0000);
		final BufferedImage b = solid(3, 2, 0x00ff00);
		BufferedImage t = tile(Arrays.asList(a, b), 2);
		assert t.getWidth() == 8 && t.getHeight() == 6 : "1x2 size " + t.getWidth() + "x" + t.getHeight();
		assert rgb(t, 0, 0) == 0xff0000 : "panel 0 not at the top left";
		assert rgb(t, 4, 2) == 0x00ff00 : "panel 1 not centred in its cell";
		assert rgb(t, 4, 0) == 0x000000 : "letterbox not black";

		// one column: heights add up
		t = tile(Arrays.asList(a, b), 1);
		assert t.getWidth() == 4 && t.getHeight() == 8 : "2x1 size " + t.getWidth() + "x" + t.getHeight();
		assert rgb(t, 0, 6) == 0x00ff00 : "panel 1 not below panel 0";

		// reading order: 3 panels in 2 columns wrap to a second row
		final BufferedImage c = solid(4, 6, 0x0000ff);
		t = tile(Arrays.asList(a, b, c), 2);
		assert t.getWidth() == 8 && t.getHeight() == 12 : "2x2 size " + t.getWidth() + "x" + t.getHeight();
		assert rgb(t, 0, 0) == 0xff0000 : "panel 0 not top-left";
		assert rgb(t, 4, 2) == 0x00ff00 : "panel 1 not top-right";
		assert rgb(t, 0, 6) == 0x0000ff : "panel 2 did not wrap to row 2, column 1";

		// odd totals are padded to even so h.264 can encode them
		t = tile(Arrays.asList(solid(3, 5, 0xffffff)), 1);
		assert t.getWidth() == 4 && t.getHeight() == 6 : "odd canvas not padded: " + t.getWidth() + "x" + t.getHeight();

		// compose: 3-frame panel + 1-frame panel -> 3 tiled frames, short one frozen
		final File tmp = File.createTempFile("multimovie", "");
		tmp.delete();
		final File d0 = new File(tmp, "a");
		final File d1 = new File(tmp, "b");
		final File out = new File(tmp, "out");
		d0.mkdirs();
		d1.mkdirs();
		for (int i = 0; i < 3; ++i)
			ImageIO.write(a, "png", new File(d0, String.format("img-%04d.png", i)));
		ImageIO.write(b, "png", new File(d1, "img-0000.png"));
		compose(Arrays.asList(d0, d1), out, 2);
		assert frames(out).length == 3 : "expected 3 composed frames";
		assert ImageIO.read(new File(out, "img-0002.png")).getWidth() == 8 : "last frame not tiled";

		System.out.println("MultiMovie self-check OK");
	}

	private static BufferedImage solid(final int w, final int h, final int rgb) {
		final BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		final Graphics2D g = img.createGraphics();
		g.setColor(new java.awt.Color(rgb));
		g.fillRect(0, 0, w, h);
		g.dispose();
		return img;
	}

	private static int rgb(final BufferedImage img, final int x, final int y) {
		return img.getRGB(x, y) & 0xffffff;
	}

	private static boolean thrown(final Runnable r) {
		try {
			r.run();
			return false;
		} catch (final IllegalArgumentException e) {
			return true;
		}
	}
}
