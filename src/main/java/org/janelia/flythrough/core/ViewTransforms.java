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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.swing.SwingUtilities;

import org.janelia.flythrough.MovieConfig;

import bdv.viewer.ViewerPanel;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.realtransform.AffineTransform3D;

/**
 * Keyframe camera positions and the math that captures / rebuilds them.
 *
 * <p>A keyframe stores the full viewer transform (12 row-packed doubles) so that
 * rotation and any orientation are preserved — not just a centre + zoom.</p>
 */
public final class ViewTransforms {

	private ViewTransforms() {}

	/**
	 * A keyframe: the full "feed" viewer transform.
	 *
	 * <p>The stored transform is the movie-space viewer transform with the
	 * canvas-centre translation removed, so that when fed through
	 * {@code SimilarityTransformAnimator} (which adds the canvas centre back at
	 * render time) it reproduces the exact captured view — independent of the
	 * movie canvas size.</p>
	 */
	public static final class KeyPoint {

		/** Full feed transform, 12 row-packed doubles (m00,m01,m02,m03,m10,…,m23). */
		public double[] transform;

		/**
		 * Channels (OME-Zarr {@code c} indices) switched off at this key point.
		 * Null or empty shows them all, so older configs keep every channel on.
		 */
		public List<Integer> hiddenChannels;

		/**
		 * Per-channel intensity range in force at this key point, as raw
		 * {@code [min, max]} keyed by channel index; it eases in over the incoming
		 * segment. Channels not listed use their own range. Only applies to channels
		 * with normalization {@code NONE} — CLAHE output is not linear in the raw values.
		 */
		public Map<Integer, int[]> channelRanges;

		/**
		 * Frames to pause on this key point before moving on. Key point 0 uses
		 * {@code holdFirstFrames} instead.
		 */
		public int holdFrames;

		/** Labels and arrows drawn over the frame while the movie holds here; null for none. */
		public List<Annotation> annotations;

		public KeyPoint() {}

		/** This key point's range override for {@code channel}, or null if it has none (or a bad one). */
		public int[] rangeFor(final int channel) {
			final int[] r = channelRanges == null ? null : channelRanges.get(channel);
			return r != null && r.length == 2 && r[0] < r[1] ? r : null;
		}

		public boolean isHidden(final int channel) {
			return hiddenChannels != null && hiddenChannels.contains(channel);
		}

		public void setHidden(final int channel, final boolean hidden) {
			if (hidden == isHidden(channel))
				return;
			if (hidden) {
				if (hiddenChannels == null)
					hiddenChannels = new ArrayList<>();
				hiddenChannels.add(channel);
			} else {
				hiddenChannels.remove(Integer.valueOf(channel));
				if (hiddenChannels.isEmpty())
					hiddenChannels = null; // keep the saved JSON free of empty lists
			}
		}

		public static KeyPoint of(final AffineTransform3D feed) {
			final KeyPoint kp = new KeyPoint();
			kp.transform = feed.getRowPackedCopy();
			return kp;
		}

		public AffineTransform3D toTransform() {
			final AffineTransform3D t = new AffineTransform3D();
			if (transform != null && transform.length == 12)
				t.set(transform);
			return t;
		}

		/** Zoom (screen pixels per world unit) for display. */
		public double displayScale() {
			final AffineTransform3D t = toTransform();
			return Math.hypot(t.get(0, 0), t.get(0, 1));
		}

		/** World point at the canvas centre, for display / labels. */
		public double[] displayCenter() {
			final double[] c = new double[3];
			toTransform().applyInverse(c, new double[]{0, 0, 0});
			return c;
		}

		@Override
		public String toString() {
			final double[] c = displayCenter();
			return String.format("centre (%.1f, %.1f, %.1f) zoom %.6f", c[0], c[1], c[2], displayScale());
		}
	}

	/**
	 * How the volume is oriented before anything else looks at it: in-plane
	 * reflections and a rotation, about the centre of the level-0 voxel grid.
	 *
	 * <p>Applied as the source transform, so it moves the data rather than the
	 * camera: a key point pins source voxels to screen positions, so re-orienting
	 * after capturing turns the image in the frame instead of invalidating the
	 * captured views.</p>
	 *
	 * <p>Reflections are applied first, then the rotation — mirroring a rotated
	 * volume and rotating a mirrored one differ, and this is the order the setup
	 * form reads in.</p>
	 *
	 * @param reflectAcrossX mirror across the x axis, i.e. negate Y (top&harr;bottom)
	 * @param reflectAcrossY mirror across the y axis, i.e. negate X (left&harr;right)
	 * @param degreesCw clockwise rotation on screen, in the XY plane about Z
	 * @param centre rotation / reflection centre, in level-0 voxels
	 */
	public static AffineTransform3D orientation(
			final boolean reflectAcrossX,
			final boolean reflectAcrossY,
			final double degreesCw,
			final double[] centre) {

		final AffineTransform3D t = new AffineTransform3D();
		if (!reflectAcrossX && !reflectAcrossY && degreesCw % 360.0 == 0.0)
			return t;

		t.translate(-centre[0], -centre[1], -centre[2]);

		if (reflectAcrossX || reflectAcrossY) {
			// reflecting ACROSS an axis negates the OTHER coordinate: the axis itself
			// is the mirror line and stays fixed
			final AffineTransform3D flip = new AffineTransform3D();
			flip.set(reflectAcrossY ? -1.0 : 1.0, 0, 0);
			flip.set(reflectAcrossX ? -1.0 : 1.0, 1, 1);
			t.preConcatenate(flip);
		}
		if (degreesCw % 360.0 != 0.0) {
			// screen Y points down, so a positive rotation about Z reads as clockwise
			final AffineTransform3D rotate = new AffineTransform3D();
			rotate.rotate(2, Math.toRadians(degreesCw));
			t.preConcatenate(rotate);
		}

		final AffineTransform3D back = new AffineTransform3D();
		back.translate(centre[0], centre[1], centre[2]);
		t.preConcatenate(back);
		return t;
	}

	/**
	 * The change in screen orientation between two settings, as a turn about the
	 * canvas centre.
	 *
	 * <p>A stored key point maps source voxels straight to screen positions, which
	 * means it <em>absorbs</em> the source orientation: re-orienting the volume
	 * alone leaves an already-captured view looking exactly as before. To make an
	 * orientation change show, the key points have to be turned by this delta.</p>
	 *
	 * <p>It is the linear part only — no centre — because key points are stored
	 * relative to the canvas centre. Composed onto one, whatever sat at the centre
	 * of the frame stays there and the image turns around it, which is what
	 * authoring in the new orientation would have produced.</p>
	 */
	public static AffineTransform3D orientationDelta(
			final boolean oldReflectAcrossX, final boolean oldReflectAcrossY, final double oldDegreesCw,
			final boolean newReflectAcrossX, final boolean newReflectAcrossY, final double newDegreesCw) {

		final double[] origin = {0, 0, 0};
		final AffineTransform3D before = orientation(oldReflectAcrossX, oldReflectAcrossY, oldDegreesCw, origin);
		final AffineTransform3D after = orientation(newReflectAcrossX, newReflectAcrossY, newDegreesCw, origin);
		return after.concatenate(before.inverse());
	}

	/**
	 * The X:Y aspect a volume presents after {@code degreesCw} of in-plane
	 * rotation: the bounding box of the turned rectangle. Reflections do not
	 * change it, and neither does the direction of the turn.
	 */
	public static double rotatedAspect(final double width, final double height, final double degreesCw) {
		final double c = Math.abs(Math.cos(Math.toRadians(degreesCw)));
		final double s = Math.abs(Math.sin(Math.toRadians(degreesCw)));
		final double w = width * c + height * s;
		final double h = width * s + height * c;
		return h > 0 ? w / h : 1.0;
	}

	/**
	 * Capture the viewer's current view as a {@link KeyPoint}, preserving the full
	 * orientation (including rotation).
	 *
	 * <p>The panel's viewer transform maps the source to panel-screen pixels; we
	 * subtract the panel-centre translation so the transform is expressed relative
	 * to the canvas centre. {@code SimilarityTransformAnimator} (with rotation
	 * centre = movie-canvas centre) then adds the movie canvas centre back at
	 * render time, so the exact view is reproduced regardless of any difference
	 * between the interactive panel size and the movie canvas size.</p>
	 */
	/** Read the level-0 source transform of the viewer's first source (identity if unavailable). */
	public static AffineTransform3D sourceTransform(final ViewerPanel vp) {
		final AffineTransform3D t = new AffineTransform3D();
		try {
			vp.state().getSources().get(0).getSpimSource().getSourceTransform(0, 0, t);
		} catch (final Exception e) {
			// leave identity
		}
		return t;
	}

	/**
	 * Capture the current view as a {@link KeyPoint}.
	 *
	 * <p>We store the <b>source&rarr;screen</b> transform ({@code viewer &middot;
	 * sourceTransform}), not the viewer (world&rarr;screen) transform. BDV can place
	 * the source in world space differently between the interactive viewer and a
	 * freshly-built offscreen viewer (its source transform is not guaranteed stable),
	 * so anchoring keyframes to the source — the one thing both viewers share — makes
	 * them reproduce identically. The renderer converts back through whatever source
	 * transform the offscreen viewer has.</p>
	 */
	public static KeyPoint capture(final ViewerPanel vp) {
		final AffineTransform3D viewer = new AffineTransform3D();
		vp.state().getViewerTransform(viewer);
		return KeyPoint.of(toKeyTransform(viewer, sourceTransform(vp), vp.getWidth(), vp.getHeight()));
	}

	/**
	 * Viewer (world&rarr;screen) transform to the stored keyframe form:
	 * source&rarr;screen, with the panel-centre translation removed.
	 */
	public static AffineTransform3D toKeyTransform(
			final AffineTransform3D viewer,
			final AffineTransform3D sourceTransform,
			final int width,
			final int height) {

		final AffineTransform3D t = viewer.copy().concatenate(sourceTransform);
		t.set(t.get(0, 3) - width / 2.0, 0, 3);
		t.set(t.get(1, 3) - height / 2.0, 1, 3);
		return t;
	}

	/**
	 * The inverse: the viewer transform that reproduces a stored keyframe on a
	 * {@code width} &times; {@code height} panel. Because the keyframe carries no
	 * canvas centre of its own, the same key point can be shown on a panel of any
	 * size.
	 */
	public static AffineTransform3D toViewerTransform(
			final AffineTransform3D keyTransform,
			final AffineTransform3D sourceTransform,
			final int width,
			final int height) {

		final AffineTransform3D t = keyTransform.copy();
		t.set(t.get(0, 3) + width / 2.0, 0, 3);
		t.set(t.get(1, 3) + height / 2.0, 1, 3);
		return t.concatenate(sourceTransform.inverse());
	}

	/**
	 * Point a viewer at a saved key point — used to open an edited movie where it
	 * starts rather than at BigDataViewer's default view.
	 *
	 * @return false if there was nothing to restore, or the panel has not been
	 *         laid out yet and so has no centre to place the view against
	 */
	public static boolean restore(final ViewerPanel vp, final KeyPoint kp) {
		if (kp == null || vp.getWidth() <= 0 || vp.getHeight() <= 0)
			return false;
		vp.state().setViewerTransform(
				toViewerTransform(kp.toTransform(), sourceTransform(vp), vp.getWidth(), vp.getHeight()));
		return true;
	}

	/**
	 * The whole volume, fitted and centred on a {@code width} &times;
	 * {@code height} canvas, turned and mirrored as its source transform says.
	 *
	 * <p>BigDataViewer's own opening view turns the volume back to its raw voxel
	 * axes, which cancels the orientation: a movie set to rotate 90&deg; would
	 * still open, and be captured, unrotated. This view only scales and
	 * translates, so whatever turn the source carries shows on screen.</p>
	 *
	 * @param sourceTransform level-0 source to world
	 * @param interval the level-0 voxel grid
	 */
	public static AffineTransform3D orientedView(
			final AffineTransform3D sourceTransform,
			final Interval interval,
			final int width,
			final int height) {

		// world bounding box of the voxel grid's outer edges
		final double[] lo = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};
		final double[] hi = {Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
		final double[] corner = new double[3];
		final double[] world = new double[3];
		for (int i = 0; i < 8; ++i) {
			for (int d = 0; d < 3; ++d)
				corner[d] = (i >> d & 1) == 0 ? interval.min(d) - 0.5 : interval.max(d) + 0.5;
			sourceTransform.apply(corner, world);
			for (int d = 0; d < 2; ++d) {
				lo[d] = Math.min(lo[d], world[d]);
				hi[d] = Math.max(hi[d], world[d]);
			}
		}
		final double s = Math.min(width / (hi[0] - lo[0]), height / (hi[1] - lo[1]));

		// centred on the middle slice, as BigDataViewer opens
		final double[] centre = new double[3];
		sourceTransform.apply(new double[]{
				(interval.min(0) + interval.max(0)) / 2.0,
				(interval.min(1) + interval.max(1)) / 2.0,
				Math.round((interval.min(2) + interval.max(2)) / 2.0)}, centre);

		final AffineTransform3D t = new AffineTransform3D();
		t.set(
				s, 0, 0, width / 2.0 - s * (lo[0] + hi[0]) / 2,
				0, s, 0, height / 2.0 - s * (lo[1] + hi[1]) / 2,
				0, 0, s, -s * centre[2]);
		return t;
	}

	/**
	 * Open a viewer where the movie starts: its first key point, if it has any;
	 * otherwise the whole volume in its set orientation (see {@link #orientedView}).
	 *
	 * <p>Only for a freshly opened viewer. A reload restores whatever the user was
	 * looking at, and doing both would race on the event queue.</p>
	 *
	 * <p>Deferred to the event queue because the panel needs to have been laid out
	 * before it has a centre to place the view against.</p>
	 */
	public static void showFirstKeyPoint(final ViewerPanel vp, final MovieConfig cfg) {
		if (!cfg.keyPoints.isEmpty()) {
			final KeyPoint first = cfg.keyPoints.get(0);
			SwingUtilities.invokeLater(() -> restore(vp, first));
			return;
		}
		SwingUtilities.invokeLater(() -> {
			if (vp.getWidth() <= 0 || vp.getHeight() <= 0 || vp.state().getSources().isEmpty())
				return;
			final Interval grid = vp.state().getSources().get(0).getSpimSource().getSource(0, 0);
			vp.state().setViewerTransform(orientedView(sourceTransform(vp), grid, vp.getWidth(), vp.getHeight()));
		});
	}

	/** Self-check: {@code java -ea -cp … org.janelia.flythrough.core.ViewTransforms} */
	public static void main(final String... args) {

		final double[] centre = {50, 30, 10};

		// no orientation asked for: identity, and 360 degrees is still no rotation
		assert isIdentity(orientation(false, false, 0, centre)) : "default is not identity";
		assert isIdentity(orientation(false, false, 360, centre)) : "360 degrees is not identity";

		// the centre is the fixed point of every orientation
		for (final double deg : new double[]{0, 37, 90, 180})
			for (final boolean rx : new boolean[]{false, true})
				for (final boolean ry : new boolean[]{false, true}) {
					final double[] out = apply(orientation(rx, ry, deg, centre), centre);
					assert near(out[0], centre[0]) && near(out[1], centre[1]) && near(out[2], centre[2])
							: "centre moved for " + rx + "/" + ry + "/" + deg;
				}

		// across the x axis: the x axis is the mirror line, so Y flips and X stays
		double[] p = apply(orientation(true, false, 0, centre), new double[]{60, 35, 12});
		assert near(p[0], 60) && near(p[1], 25) && near(p[2], 12) : "reflect across x: " + str(p);

		// across the y axis: X flips, Y stays
		p = apply(orientation(false, true, 0, centre), new double[]{60, 35, 12});
		assert near(p[0], 40) && near(p[1], 35) && near(p[2], 12) : "reflect across y: " + str(p);

		// 90 degrees clockwise on screen: (+10, 0) from the centre goes to (0, +10),
		// and +Y is downward, so right becomes down
		p = apply(orientation(false, false, 90, centre), new double[]{60, 30, 12});
		assert near(p[0], 50) && near(p[1], 40) && near(p[2], 12) : "rotate 90 cw: " + str(p);

		// reflections come before the rotation: offset (10, 5) flips to (10, -5),
		// which the turn sends to (5, 10)
		p = apply(orientation(true, false, 90, centre), new double[]{60, 35, 12});
		assert near(p[0], 55) && near(p[1], 40) && near(p[2], 12) : "reflect-then-rotate: " + str(p);

		// the other order would land somewhere else, so the order is doing work
		final AffineTransform3D rotateThenFlip = new AffineTransform3D();
		rotateThenFlip.translate(-centre[0], -centre[1], -centre[2]);
		final AffineTransform3D rot = new AffineTransform3D();
		rot.rotate(2, Math.toRadians(90));
		rotateThenFlip.preConcatenate(rot);
		final AffineTransform3D fl = new AffineTransform3D();
		fl.set(-1.0, 1, 1);
		rotateThenFlip.preConcatenate(fl);
		final AffineTransform3D back2 = new AffineTransform3D();
		back2.translate(centre[0], centre[1], centre[2]);
		rotateThenFlip.preConcatenate(back2);
		final double[] other = apply(rotateThenFlip, new double[]{60, 35, 12});
		assert !(near(other[0], p[0]) && near(other[1], p[1])) : "reflect/rotate order does not matter?";

		// reflecting across both axes is a 180 degree turn
		final double[] both = apply(orientation(true, true, 0, centre), new double[]{60, 35, 12});
		final double[] half = apply(orientation(false, false, 180, centre), new double[]{60, 35, 12});
		assert near(both[0], half[0]) && near(both[1], half[1]) : "XY reflection is not a 180 turn";

		// rotation turns the aspect over; 45 degrees is the squarest a rectangle gets
		assert near(rotatedAspect(200, 100, 0), 2.0) : "unrotated aspect";
		assert near(rotatedAspect(200, 100, 90), 0.5) : "90 degrees should invert the aspect";
		assert near(rotatedAspect(200, 100, 180), 2.0) : "180 degrees should restore the aspect";
		assert near(rotatedAspect(200, 100, 45), 1.0) : "45 degrees should be square";
		assert near(rotatedAspect(100, 100, 37), 1.0) : "a square stays square at any angle";

		// a key point must survive the trip out to storage and back
		final AffineTransform3D source = new AffineTransform3D();
		source.set(0.5, 0, 0, 3,
		           0, 0.5, 0, -7,
		           0, 0, 0.25, 11);
		final AffineTransform3D viewer = new AffineTransform3D();
		viewer.set(1.3, -0.4, 0.05, 210,
		           0.4, 1.3, -0.02, -95,
		           0, 0, 1.1, 17);

		final AffineTransform3D key = toKeyTransform(viewer, source, 800, 600);
		final AffineTransform3D back = toViewerTransform(key, source, 800, 600);
		for (int r = 0; r < 3; ++r)
			for (int col = 0; col < 4; ++col)
				assert near(back.get(r, col), viewer.get(r, col))
						: "round trip lost " + r + "," + col + ": " + back.get(r, col) + " vs " + viewer.get(r, col);

		// the same key point on a different canvas differs only by the new centre,
		// which is what makes a saved movie replayable at any screen size
		final AffineTransform3D bigger = toViewerTransform(key, source, 1024, 768);
		assert near(bigger.get(0, 3) - back.get(0, 3), (1024 - 800) / 2.0) : "x centre not tracking the canvas";
		assert near(bigger.get(1, 3) - back.get(1, 3), (768 - 600) / 2.0) : "y centre not tracking the canvas";
		for (int r = 0; r < 3; ++r)
			for (int col = 0; col < 3; ++col)
				assert near(bigger.get(r, col), back.get(r, col)) : "canvas size changed the rotation/scale";

		// no change means no delta
		assert nearIdentity(orientationDelta(false, false, 0, false, false, 0)) : "no-op delta is not identity";
		assert nearIdentity(orientationDelta(true, false, 30, true, false, 30)) : "same settings should cancel";

		// the delta is a pure turn about the canvas centre: the centre is fixed and
		// a point 10 to the right of it swings to 10 below, as a 90 cw turn should
		final AffineTransform3D delta = orientationDelta(false, false, 0, false, false, 90);
		double[] q = apply(delta, new double[]{0, 0, 0});
		assert near(q[0], 0) && near(q[1], 0) : "canvas centre moved: " + str(q);
		q = apply(delta, new double[]{10, 0, 0});
		assert near(q[0], 0) && near(q[1], 10) : "delta is not a 90 cw turn: " + str(q);

		// going back undoes it exactly
		final AffineTransform3D there = orientationDelta(false, false, 0, true, false, 55);
		final AffineTransform3D backAgain = orientationDelta(true, false, 55, false, false, 0);
		there.preConcatenate(backAgain);
		assert nearIdentity(there) : "a change and its reverse should cancel";

		// the opening view shows the orientation instead of undoing it: a key point
		// captured from it carries the turn and the flip, and the volume fits centred
		final Interval grid = new FinalInterval(new long[]{0, 0, 0}, new long[]{199, 99, 9});
		final double[] mid = {100, 50, 5};
		for (final double deg : new double[]{0, 90, 270})
			for (final boolean rx : new boolean[]{false, true}) {
				final AffineTransform3D src = orientation(rx, false, deg, mid);
				final AffineTransform3D opened = orientedView(src, grid, 400, 300).concatenate(src);
				final AffineTransform3D turn = orientation(rx, false, deg, new double[3]);
				final double s = Math.hypot(opened.get(0, 0), opened.get(1, 0));
				for (int r = 0; r < 2; ++r)
					for (int col = 0; col < 2; ++col)
						assert near(opened.get(r, col), s * turn.get(r, col)) : "opening view lost the orientation at " + deg + (rx ? " flipped" : "");
				final double[] c = apply(opened, new double[]{99.5, 49.5, 5});
				assert near(c[0], 200) && near(c[1], 150) : "volume not centred: " + str(c);
				// 200 x 100 voxels turned 90 degrees is 100 x 200, which fits 300 high at 1.5 px per voxel
				assert near(s, deg % 180 == 0 ? 2.0 : 1.5) : "volume not fitted, " + s + " px/voxel at " + deg;
			}

		System.out.println("ViewTransforms self-check OK");
	}

	private static double[] apply(final AffineTransform3D t, final double[] p) {
		final double[] out = new double[3];
		t.apply(p, out);
		return out;
	}

	private static boolean isIdentity(final AffineTransform3D t) {
		return t.isIdentity();
	}

	/** Identity to within rounding — composing rotations never lands exactly. */
	private static boolean nearIdentity(final AffineTransform3D t) {
		for (int r = 0; r < 3; ++r)
			for (int c = 0; c < 4; ++c)
				if (!near(t.get(r, c), r == c ? 1.0 : 0.0))
					return false;
		return true;
	}

	private static boolean near(final double a, final double b) {
		return Math.abs(a - b) < 1e-9;
	}

	private static String str(final double[] p) {
		return String.format("(%.3f, %.3f, %.3f)", p[0], p[1], p[2]);
	}
}
