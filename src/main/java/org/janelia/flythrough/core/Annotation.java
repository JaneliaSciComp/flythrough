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

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.geom.AffineTransform;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.util.List;

/**
 * A text label with an optional arrow, drawn over the frame while the movie
 * holds on a key point. Positions are in pixels of the movie frame
 * ({@code screenWidth} &times; {@code screenHeight}); sizes scale with the frame
 * height so a 720p layout keeps its proportions.
 */
public final class Annotation {

	public String text = "";
	/** Centre of the text, in frame pixels. */
	public double x, y;
	/** Arrow {@code {tailX, tailY, tipX, tipY}} in frame pixels; null for text only. */
	public double[] arrow;
	/** Font size in pixels at 720 lines; 0 for the default. */
	public int fontSize = 0;
	public boolean bold = true;
	/** Text color as {@code #rrggbb}; null or unreadable is white. Arrows stay white. */
	public String color;

	private static final int DEFAULT_FONT = 32;
	private static final double SHAFT = 10, HEAD_WIDTH = 32, HEAD_LENGTH = 30;

	public Annotation() {}

	public Annotation(final String text, final double x, final double y, final double[] arrow) {
		this.text = text;
		this.x = x;
		this.y = y;
		this.arrow = arrow;
	}

	public Annotation copy() {
		final Annotation a = new Annotation(text, x, y, arrow == null ? null : arrow.clone());
		a.fontSize = fontSize;
		a.bold = bold;
		a.color = color;
		return a;
	}

	public Color textColor() {
		try {
			return color == null ? Color.WHITE : new Color(Integer.parseInt(color.trim().replace("#", ""), 16));
		} catch (final NumberFormatException e) {
			return Color.WHITE;
		}
	}

	public Font font(final int frameHeight) {
		final int size = (int) Math.round((fontSize > 0 ? fontSize : DEFAULT_FONT) * frameHeight / 720.0);
		return new Font("Helvetica", bold ? Font.BOLD : Font.PLAIN, Math.max(6, size));
	}

	/** The text's box in frame pixels (empty text gives an empty box at its centre). */
	public Rectangle2D textBounds(final int frameHeight) {
		final Font f = font(frameHeight);
		final FontRenderContext frc = new FontRenderContext(null, true, true);
		final Rectangle2D b = f.getStringBounds(text == null ? "" : text, frc);
		final double h = f.getLineMetrics("Ag", frc).getAscent() + f.getLineMetrics("Ag", frc).getDescent();
		return new Rectangle2D.Double(x - b.getWidth() / 2, y - h / 2, b.getWidth(), h);
	}

	/**
	 * Draw annotations onto a {@code width} &times; {@code height} frame, over a
	 * feathered dark patch behind each label's text.
	 */
	public static void drawAll(final Graphics2D g, final List<Annotation> list, final int width, final int height) {
		drawAll(g, list, width, height, 1, 1, null);
	}

	/**
	 * As above, with the labels (text and arrows) and the darkening faded separately.
	 *
	 * @param labels opacity of text and arrows, 0 to 1
	 * @param shade opacity of the darkening, 0 to 1
	 * @param toLayout maps this frame's pixels to the frame the layout was made on
	 *        (the key point's own view), so the darkening stays on the tissue while
	 *        the camera moves towards or away from it; null when they are the same
	 */
	public static void drawAll(final Graphics2D g, final List<Annotation> list, final int width, final int height,
			final float labels, final float shade, final AffineTransform toLayout) {
		if (list == null || list.isEmpty())
			return;
		if (shade > 0)
			shade(g, list, width, height, Math.min(1, shade), toLayout);
		if (labels <= 0)
			return;
		final java.awt.Composite before = g.getComposite();
		g.setComposite(java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, Math.min(1, labels)));
		for (final Annotation a : list)
			a.paint(g, height);
		g.setComposite(before);
	}

	// ponytail: one darkness and feather for every movie, move to MovieConfig if they need tuning per movie
	/** Darkness right behind the text, 0 (none) to 1 (black). */
	private static final double SHADE = 0.5;
	/** Distance in pixels at 720p over which the darkening fades out from the text's box. */
	private static final double SHADE_FEATHER = 350;

	/**
	 * Darken behind the text: full {@link #SHADE} inside each text box, fading
	 * smoothly to nothing {@link #SHADE_FEATHER} pixels out. Where labels' patches
	 * overlap the darker one wins, so close labels don't stack into a black hole.
	 * Worked out on a coarse grid and stretched smoothly: the falloff is far wider
	 * than a grid cell, so it looks the same at a fraction of the cost. Distances
	 * are measured in the layout's frame, so the patch moves and zooms with the tissue.
	 */
	private static void shade(final Graphics2D g, final List<Annotation> list, final int width, final int height,
			final float opacity, final AffineTransform toLayout) {
		final double feather = SHADE_FEATHER * height / 720.0;
		final java.util.List<Rectangle2D> boxes = new java.util.ArrayList<>();
		for (final Annotation a : list)
			if (a.text != null && !a.text.trim().isEmpty())
				boxes.add(a.textBounds(height));
		if (boxes.isEmpty() || feather <= 0)
			return;
		final int step = 8;
		final int mw = width / step + 2, mh = height / step + 2;
		final java.awt.image.BufferedImage mask = new java.awt.image.BufferedImage(mw, mh, java.awt.image.BufferedImage.TYPE_INT_ARGB);
		final Point2D.Double p = new Point2D.Double();
		for (int j = 0; j < mh; ++j)
			for (int i = 0; i < mw; ++i) {
				p.setLocation(i * step, j * step);
				if (toLayout != null)
					toLayout.transform(p, p);
				final double px = p.x, py = p.y;
				double a = 0;
				for (final Rectangle2D b : boxes) {
					final double dx = Math.max(0, Math.max(b.getMinX() - px, px - b.getMaxX()));
					final double dy = Math.max(0, Math.max(b.getMinY() - py, py - b.getMaxY()));
					final double t = Math.min(1, Math.hypot(dx, dy) / feather);
					a = Math.max(a, 1 - t * t * (3 - 2 * t)); // smoothstep: soft at both ends
				}
				mask.setRGB(i, j, (int) Math.round(255 * SHADE * opacity * a) << 24);
			}
		final Object interp = g.getRenderingHint(RenderingHints.KEY_INTERPOLATION);
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		// cell (i, j) samples pixel (i*step, j*step); shift by half a cell so it lands there
		g.drawImage(mask, -step / 2, -step / 2, mw * step, mh * step, null);
		if (interp != null)
			g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, interp);
	}

	private void paint(final Graphics2D g, final int frameHeight) {
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		if (text != null && !text.isEmpty()) {
			final Font f = font(frameHeight);
			g.setFont(f);
			g.setColor(textColor());
			final Rectangle2D b = textBounds(frameHeight);
			g.drawString(text, (float) b.getX(), (float) (b.getY() + f.getLineMetrics(text, g.getFontRenderContext()).getAscent()));
		}
		g.setColor(Color.WHITE);
		if (arrow == null || arrow.length != 4)
			return;
		final double sc = frameHeight / 720.0;
		final double len = Math.hypot(arrow[2] - arrow[0], arrow[3] - arrow[1]);
		if (len < 1)
			return;
		final double ux = (arrow[2] - arrow[0]) / len, uy = (arrow[3] - arrow[1]) / len;
		final double head = Math.min(HEAD_LENGTH * sc, len);
		final double bx = arrow[2] - ux * head, by = arrow[3] - uy * head;
		final double hw = HEAD_WIDTH * sc / 2;
		g.setStroke(new BasicStroke((float) (SHAFT * sc), BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER));
		// the shaft stops inside the head so its square end never pokes out of the sides
		g.draw(new java.awt.geom.Line2D.Double(arrow[0], arrow[1], bx + ux * 4 * sc, by + uy * 4 * sc));
		final Polygon p = new Polygon();
		p.addPoint((int) Math.round(arrow[2]), (int) Math.round(arrow[3]));
		p.addPoint((int) Math.round(bx - uy * hw), (int) Math.round(by + ux * hw));
		p.addPoint((int) Math.round(bx + uy * hw), (int) Math.round(by - ux * hw));
		g.fill(p);
	}
}
