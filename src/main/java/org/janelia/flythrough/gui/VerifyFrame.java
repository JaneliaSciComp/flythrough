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
package org.janelia.flythrough.gui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Image;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;

import org.janelia.flythrough.MovieConfig;
import org.janelia.flythrough.MovieConfig.Segment;
import org.janelia.flythrough.Flythrough;
import org.janelia.flythrough.core.Annotation;
import org.janelia.flythrough.core.MovieRenderer;
import org.janelia.flythrough.core.MovieViewer;
import org.janelia.flythrough.core.Notify;
import org.janelia.flythrough.core.ViewTransforms.KeyPoint;

import bdv.util.BdvStackSource;
import bdv.viewer.ViewerPanel;

/**
 * Stage 3: verify and time the movie. Each key point row shows a thumbnail and
 * its own editable frame count + acceleration (the motion INTO that key point),
 * so segments can be sped up or slowed down individually. The first key point
 * can be held; the movie can return to it at the end. Rows can be dragged (or
 * moved with the arrow buttons) to reorder key points.
 */
public class VerifyFrame extends JFrame {

	private static final long serialVersionUID = 1L;

	/** A key point bundled with its incoming-segment timing and thumbnail. */
	private static class Row {
		final KeyPoint kp;
		int frames;
		int accel;
		BufferedImage thumb;

		Row(final KeyPoint kp, final Segment seg) {
			this.kp = kp;
			this.frames = seg.frames;
			this.accel = seg.accel;
		}
	}

	private final MovieConfig cfg;
	private final BdvStackSource<?> bdv;

	private final List<Row> rows = new ArrayList<>();
	private final JPanel rowsPanel = new JPanel();

	private final int thumbWidth = 220;
	/** Hidden, non-volatile viewer the thumbnails are drawn from; kept so a channel toggle can redraw one. */
	private volatile BdvStackSource<?> thumbBdv;
	private final int thumbHeight;

	// hold / return editors
	private final JCheckBox holdEnabled = new JCheckBox("Hold on first key point");
	private final JSpinner holdSeconds = secondsSpinner();
	private final JCheckBox returnEnabled = new JCheckBox("Return to first key point at end");
	private final JSpinner returnSeconds = secondsSpinner();
	private final JComboBox<String> returnAccel = new JComboBox<>(MovieRenderer.ACCEL_NAMES);

	// captions
	private final JPanel labelsPanel = new JPanel();
	private final JButton addLabel = new JButton("Add caption");

	private final JButton saveButton = new JButton("Save config");
	private final JButton renderButton = new JButton("Render movie now");
	/** Multi-volume only: save and hand back to the coordinator; null = single movie. */
	private final Runnable onDone;
	private final JButton doneButton = new JButton("Done → next panel");

	private int dragFrom = -1;

	public VerifyFrame(final MovieConfig cfg, final BdvStackSource<?> bdv) {
		this(cfg, bdv, "Movie Maker – Verify", null);
	}

	public VerifyFrame(final MovieConfig cfg, final BdvStackSource<?> bdv, final String title, final Runnable onDone) {
		super(title);
		this.cfg = cfg;
		this.bdv = bdv;
		this.onDone = onDone;
		this.thumbHeight = Math.round(thumbWidth * (float) cfg.screenHeight / cfg.screenWidth);
		setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);

		cfg.syncSegments();
		for (int i = 0; i < cfg.keyPoints.size(); ++i)
			rows.add(new Row(cfg.keyPoints.get(i), cfg.segments.get(i)));

		buildUi();
		loadTimingFromConfig();
		rebuildLabels();
		rebuildRows();
		pack();
		setSize(Math.max(getWidth(), 520), Math.min(900, thumbHeight * Math.min(rows.size(), 4) + 260));
		setLocationRelativeTo(null);
		renderThumbnailsInBackground();
	}

	private void buildUi() {
		rowsPanel.setLayout(new BoxLayout(rowsPanel, BoxLayout.Y_AXIS));

		final JPanel holdEditor = new JPanel(new FlowLayout(FlowLayout.LEFT));
		holdEditor.setBorder(BorderFactory.createTitledBorder("Start"));
		holdEditor.add(holdEnabled);
		holdEditor.add(new JLabel("seconds:"));
		holdEditor.add(holdSeconds);

		labelsPanel.setLayout(new BoxLayout(labelsPanel, BoxLayout.Y_AXIS));
		addLabel.addActionListener(e -> {
			cfg.labels.add(new MovieConfig.Label("", 0, Math.min(2, rows.size())));
			rebuildLabels();
		});
		final JPanel labelsBox = new JPanel(new BorderLayout());
		labelsBox.setBorder(BorderFactory.createTitledBorder(
				"Captions (centred across the top; shown from one key point up to, but not including, another)"));
		labelsBox.add(labelsPanel, BorderLayout.CENTER);
		final JPanel labelButtons = new JPanel(new FlowLayout(FlowLayout.LEFT));
		labelButtons.add(addLabel);
		labelsBox.add(labelButtons, BorderLayout.SOUTH);

		final JPanel returnEditor = new JPanel(new FlowLayout(FlowLayout.LEFT));
		returnEditor.setBorder(BorderFactory.createTitledBorder("End"));
		returnEditor.add(returnEnabled);
		returnEditor.add(new JLabel("seconds:"));
		returnEditor.add(returnSeconds);
		returnEditor.add(new JLabel("acceleration:"));
		returnEditor.add(returnAccel);

		final JScrollPane listScroll = new JScrollPane(rowsPanel);
		listScroll.setBorder(BorderFactory.createTitledBorder("Key points (drag a thumbnail or use ▲▼ to reorder)"));
		listScroll.getVerticalScrollBar().setUnitIncrement(16);

		saveButton.addActionListener(e -> onSave());
		renderButton.addActionListener(e -> onRender());
		final JPanel south = new JPanel();
		south.add(saveButton);
		south.add(renderButton);
		if (onDone != null) {
			// In a multi-volume movie the panels are rendered together at the end, so
			// this panel's job finishes at "save the timing and move on".
			renderButton.setToolTipText("Renders this panel on its own; the multi-volume window renders them all together");
			doneButton.addActionListener(e -> onDoneClicked());
			south.add(doneButton);
		}

		// return editor + action buttons stacked at the bottom
		final JPanel southStack = new JPanel();
		southStack.setLayout(new BoxLayout(southStack, BoxLayout.Y_AXIS));
		southStack.add(labelsBox);
		southStack.add(returnEditor);
		southStack.add(south);

		getContentPane().setLayout(new BorderLayout());
		getContentPane().add(holdEditor, BorderLayout.NORTH);
		getContentPane().add(listScroll, BorderLayout.CENTER);
		getContentPane().add(southStack, BorderLayout.SOUTH);
	}

	/** One editor row per caption: text, the key-point span, and a remove button. */
	private void rebuildLabels() {
		labelsPanel.removeAll();
		for (int i = 0; i < cfg.labels.size(); ++i) {
			final MovieConfig.Label label = cfg.labels.get(i);
			final JPanel line = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));

			final JTextField text = new JTextField(label.text, 22);
			SetupPanel.onEdit(text, () -> label.text = text.getText());
			line.add(new JLabel("text:"));
			line.add(text);

			// -1 on the "to" spinner means "run to the end of the movie"
			final JSpinner from = new JSpinner(new SpinnerNumberModel(
					Math.max(0, Math.min(label.fromKeyPoint, Math.max(0, rows.size() - 1))), 0, 10000, 1));
			from.addChangeListener(e -> label.fromKeyPoint = (Integer) from.getValue());
			final JSpinner to = new JSpinner(new SpinnerNumberModel(
					Math.max(-1, label.toKeyPoint), -1, 10000, 1));
			to.setToolTipText("Exclusive: the caption stops when this key point is reached. -1 = to the end.");
			to.addChangeListener(e -> label.toKeyPoint = (Integer) to.getValue());
			line.add(new JLabel("from #"));
			line.add(from);
			line.add(new JLabel("until #"));
			line.add(to);

			final JSpinner size = new JSpinner(new SpinnerNumberModel(Math.max(0, label.fontSize), 0, 400, 2));
			size.setToolTipText("Maximum font size in pixels; 0 sizes it from the frame height.");
			size.addChangeListener(e -> label.fontSize = (Integer) size.getValue());
			line.add(new JLabel("size:"));
			line.add(size);

			final int index = i;
			final JButton remove = new JButton("✕");
			remove.setToolTipText("Remove this caption");
			remove.addActionListener(e -> {
				cfg.labels.remove(index);
				rebuildLabels();
			});
			line.add(remove);

			labelsPanel.add(line);
		}
		labelsPanel.revalidate();
		labelsPanel.repaint();
	}

	// ---- row panels ----

	private void rebuildRows() {
		rowsPanel.removeAll();
		for (int i = 0; i < rows.size(); ++i)
			rowsPanel.add(new RowPanel(rows.get(i), i));
		rowsPanel.revalidate();
		rowsPanel.repaint();
	}

	private class RowPanel extends JPanel {
		private static final long serialVersionUID = 1L;
		final Row row;
		final int position;

		RowPanel(final Row row, final int position) {
			this.row = row;
			this.position = position;
			setLayout(new BorderLayout(8, 0));
			setBorder(BorderFactory.createCompoundBorder(
					BorderFactory.createMatteBorder(0, 0, 1, 0, Color.LIGHT_GRAY),
					BorderFactory.createEmptyBorder(4, 4, 4, 4)));
			setAlignmentX(LEFT_ALIGNMENT);
			final int h = thumbHeight + 8;
			setMaximumSize(new Dimension(Integer.MAX_VALUE, h));

			// thumbnail (drag handle)
			final JLabel thumb = new JLabel();
			thumb.setPreferredSize(new Dimension(thumbWidth, thumbHeight));
			thumb.setHorizontalAlignment(JLabel.CENTER);
			thumb.setOpaque(true);
			thumb.setBackground(Color.DARK_GRAY);
			thumb.setToolTipText("Drag to reorder");
			thumb.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
			if (row.thumb != null)
				thumb.setIcon(new ImageIcon(row.thumb));
			else
				thumb.setText("rendering…");
			installDrag(thumb);
			add(thumb, BorderLayout.WEST);

			// controls
			final JPanel controls = new JPanel();
			controls.setLayout(new BoxLayout(controls, BoxLayout.Y_AXIS));

			final double[] c = row.kp.displayCenter();
			final JLabel title = new JLabel(String.format("#%d  (%.0f, %.0f, %.0f)  zoom %.5f",
					position, c[0], c[1], c[2], row.kp.displayScale()));
			title.setAlignmentX(LEFT_ALIGNMENT);
			controls.add(title);

			final JPanel timing = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
			timing.setAlignmentX(LEFT_ALIGNMENT);
			if (position == 0) {
				timing.add(new JLabel("start of movie (use \"Hold\" above to pause here)"));
			} else {
				final JSpinner frames = secondsSpinner();
				frames.setValue(toSeconds(row.frames));
				frames.addChangeListener(e -> row.frames = toFrames(frames));
				final JComboBox<String> accel = new JComboBox<>(MovieRenderer.ACCEL_NAMES);
				accel.setSelectedIndex(clampAccelIndex(row.accel));
				accel.addActionListener(e -> row.accel = accel.getSelectedIndex());
				timing.add(new JLabel("seconds in:"));
				timing.add(frames);
				timing.add(new JLabel("accel:"));
				timing.add(accel);
			}
			controls.add(timing);

			final JPanel annotate = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
			annotate.setAlignmentX(LEFT_ALIGNMENT);
			if (position > 0) {
				final JSpinner hold = secondsSpinner();
				hold.setValue(toSeconds(row.kp.holdFrames));
				hold.setToolTipText("Seconds to pause here before moving on; annotations show during the pause");
				hold.addChangeListener(e -> row.kp.holdFrames = toFrames(hold));
				annotate.add(new JLabel("hold:"));
				annotate.add(hold);
			}
			final int n = row.kp.annotations == null ? 0 : row.kp.annotations.size();
			final JButton labels = new JButton(n == 0 ? "Annotate…" : "Annotate… (" + n + ")");
			labels.setToolTipText("Lay out labels and arrows shown while the movie holds on this key point");
			labels.addActionListener(e -> annotate(row, labels));
			annotate.add(labels);
			controls.add(annotate);

			final List<MovieConfig.Channel> channels = cfg.displayChannels();
			if (channels.size() > 1) {
				final JPanel shown = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
				shown.setAlignmentX(LEFT_ALIGNMENT);
				shown.add(new JLabel("channels:"));
				for (final MovieConfig.Channel ch : channels) {
					final JCheckBox box = new JCheckBox(swatch(ch), !row.kp.isHidden(ch.index));
					box.setToolTipText("Show channel " + ch.index + " at this key point; it fades over the motion into it");
					box.addActionListener(e -> {
						row.kp.setHidden(ch.index, !box.isSelected());
						rerenderThumb(row);
					});
					shown.add(box);
				}
				controls.add(shown);
			}

			final JPanel move = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
			move.setAlignmentX(LEFT_ALIGNMENT);
			final JButton up = new JButton("▲");
			up.setEnabled(position > 0);
			up.addActionListener(e -> moveRow(position, position - 1));
			final JButton down = new JButton("▼");
			down.setEnabled(position < rows.size() - 1);
			down.addActionListener(e -> moveRow(position, position + 1));
			move.add(up);
			move.add(down);
			controls.add(move);

			add(controls, BorderLayout.CENTER);
		}

		private void installDrag(final JComponent handle) {
			final MouseAdapter ma = new MouseAdapter() {
				@Override
				public void mousePressed(final MouseEvent e) {
					dragFrom = position;
				}

				@Override
				public void mouseReleased(final MouseEvent e) {
					if (dragFrom < 0)
						return;
					final Point p = SwingUtilities.convertPoint(handle, e.getPoint(), rowsPanel);
					final int to = rowIndexAt(p);
					moveRow(dragFrom, to);
					dragFrom = -1;
				}
			};
			handle.addMouseListener(ma);
			handle.addMouseMotionListener(ma);
		}
	}

	/** Which row position contains point p (in rowsPanel coordinates); clamps to ends. */
	private int rowIndexAt(final Point p) {
		Component c = SwingUtilities.getDeepestComponentAt(rowsPanel, p.x, p.y);
		while (c != null && !(c instanceof RowPanel))
			c = c.getParent();
		if (c instanceof RowPanel)
			return ((RowPanel) c).position;
		// past the last row -> drop at the end
		if (p.y >= rowsPanel.getHeight() - 1)
			return rows.size() - 1;
		return dragFrom;
	}

	private void moveRow(final int from, int to) {
		if (from < 0 || from >= rows.size())
			return;
		to = Math.max(0, Math.min(rows.size() - 1, to));
		if (from == to)
			return;
		final Row r = rows.remove(from);
		rows.add(to, r);
		rebuildRows();
	}

	/** Timing is edited in seconds but stored in frames, so the config and renderer are unchanged. */
	private static JSpinner secondsSpinner() {
		return new JSpinner(new SpinnerNumberModel(2.0, 0.0, 100000.0, 0.5));
	}

	private double toSeconds(final int frames) {
		return Math.max(0, frames) / (double) Math.max(1, cfg.fps);
	}

	private int toFrames(final JSpinner seconds) {
		return (int) Math.round(((Number) seconds.getValue()).doubleValue() * Math.max(1, cfg.fps));
	}

	private static int clampAccelIndex(final int accel) {
		return Math.max(0, Math.min(MovieRenderer.ACCEL_NAMES.length - 1, accel));
	}

	// ---- timing config ----

	private void loadTimingFromConfig() {
		holdEnabled.setSelected(cfg.holdFirstFrames > 0);
		holdSeconds.setValue(toSeconds(cfg.holdFirstFrames));
		returnEnabled.setSelected(cfg.returnToFirst);
		returnSeconds.setValue(toSeconds(cfg.returnFrames));
		returnAccel.setSelectedIndex(clampAccelIndex(cfg.returnAccel));
	}

	private void writeBack() {
		final List<KeyPoint> kps = new ArrayList<>();
		final List<Segment> segs = new ArrayList<>();
		for (final Row r : rows) {
			kps.add(r.kp);
			segs.add(new Segment(r.frames, r.accel));
		}
		cfg.keyPoints = kps;
		cfg.segments = segs;
		cfg.syncSegments(); // pins segments[0] to a no-op (start point has no incoming motion)
		cfg.holdFirstFrames = holdEnabled.isSelected() ? toFrames(holdSeconds) : 0;
		cfg.returnToFirst = returnEnabled.isSelected();
		cfg.returnFrames = toFrames(returnSeconds);
		cfg.returnAccel = returnAccel.getSelectedIndex();
	}

	private File configFile() {
		return cfg.configFile();
	}

	private void onSave() {
		writeBack();
		try {
			final File f = configFile();
			cfg.save(f);
			JOptionPane.showMessageDialog(this, "Saved config to\n" + f.getAbsolutePath(), "Saved", JOptionPane.INFORMATION_MESSAGE);
		} catch (final Exception ex) {
			ex.printStackTrace();
			JOptionPane.showMessageDialog(this, "Failed to save:\n" + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
		}
	}

	/** Multi-volume: persist this panel's config, then hand control back. */
	private void onDoneClicked() {
		if (cfg.keyPoints.isEmpty()) {
			JOptionPane.showMessageDialog(this, "Capture at least one key point for this panel first.", "No key points", JOptionPane.WARNING_MESSAGE);
			return;
		}
		writeBack();
		try {
			cfg.save(configFile());
		} catch (final Exception ex) {
			ex.printStackTrace();
			JOptionPane.showMessageDialog(this, "Failed to save config:\n" + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
			return;
		}
		setVisible(false);
		dispose();
		onDone.run();
	}

	private void onRender() {
		writeBack();
		final File f = configFile();
		try {
			cfg.save(f);
		} catch (final Exception ex) {
			ex.printStackTrace();
			JOptionPane.showMessageDialog(this, "Failed to save config:\n" + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
			return;
		}

		renderButton.setEnabled(false);
		saveButton.setEnabled(false);
		renderButton.setText("Rendering…");

		final long start = System.currentTimeMillis();
		new SwingWorker<Void, Void>() {
			@Override
			protected Void doInBackground() throws Exception {
				Flythrough.render(cfg);
				return null;
			}

			@Override
			protected void done() {
				renderButton.setEnabled(true);
				saveButton.setEnabled(true);
				renderButton.setText("Render movie now");
				try {
					get();
					Notify.send("Render done", "Rendered " + cfg.moviePath + " in " + Notify.elapsed(start));
					JOptionPane.showMessageDialog(VerifyFrame.this,
							"Rendered PNG frames to\n" + new java.io.File(cfg.moviePath, "images"),
							"Done", JOptionPane.INFORMATION_MESSAGE);
				} catch (final Exception ex) {
					ex.printStackTrace();
					Notify.send("Render failed", ex.getMessage() + " (after " + Notify.elapsed(start) + ")");
					JOptionPane.showMessageDialog(VerifyFrame.this, "Render failed:\n" + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
				}
			}
		}.execute();
	}

	// ---- thumbnails ----

	/** A checkbox label: the channel's color as a swatch, then its index. */
	static String swatch(final MovieConfig.Channel ch) {
		return String.format("<html><font color='#%06x'>&#9632;</font> %d</html>", ch.rgb() & 0xffffff, ch.index);
	}

	@Override
	public void dispose() {
		final BdvStackSource<?> handle = thumbBdv;
		thumbBdv = null;
		if (handle != null)
			SwingUtilities.invokeLater(() -> handle.getBdvHandle().close());
		super.dispose();
	}

	/** A row's key point at full movie size, as the movie shows it on arrival (annotations optional; the legend always, where it is up). */
	private BufferedImage renderKeyPoint(final ViewerPanel vp, final Row r, final boolean annotations) {
		final int k = rows.indexOf(r);
		final BufferedImage full = MovieRenderer.renderSingleFrame(
				vp, cfg.screenWidth, cfg.screenHeight, r.kp.toTransform(),
				cfg.captionAtKeyPoint(k), cfg.captionFontSizeAtKeyPoint(k), cfg.channelWeights(r.kp), cfg.channelRanges(r.kp));
		final java.awt.Graphics2D g = full.createGraphics();
		if (annotations)
			Annotation.drawAll(g, r.kp.annotations, cfg.screenWidth, cfg.screenHeight);
		if (cfg.legendAtKeyPoint(k))
			MovieRenderer.drawLegend(g, cfg.legendColors(), cfg.legendTexts(), cfg.screenWidth, cfg.screenHeight);
		g.dispose();
		return full;
	}

	/** Render the row's frame, then open the annotation editor on it. */
	private void annotate(final Row r, final JButton button) {
		final BdvStackSource<?> handle = thumbBdv;
		if (handle == null) {
			JOptionPane.showMessageDialog(this, "The key point previews are still loading; try again in a moment.");
			return;
		}
		button.setEnabled(false);
		button.setText("rendering…");
		new SwingWorker<BufferedImage, Void>() {
			@Override
			protected BufferedImage doInBackground() {
				return renderKeyPoint(handle.getBdvHandle().getViewerPanel(), r, false);
			}

			@Override
			protected void done() {
				final BufferedImage full;
				try {
					full = get();
				} catch (final Exception ex) {
					ex.printStackTrace();
					rebuildRows();
					return;
				}
				final int k = rows.indexOf(r);
				final List<Annotation> edited = AnnotationEditor.edit(VerifyFrame.this, "Annotate key point #" + k, full, r.kp.annotations);
				if (edited != null) {
					r.kp.annotations = edited.isEmpty() ? null : edited;
					// annotations only show during a hold, so give them one
					if (!edited.isEmpty() && k > 0 && r.kp.holdFrames <= 0)
						r.kp.holdFrames = 3 * Math.max(1, cfg.fps);
					if (!edited.isEmpty() && k == 0 && !holdEnabled.isSelected()) {
						holdEnabled.setSelected(true);
						holdSeconds.setValue(3.0);
					}
				}
				rerenderThumb(r);
			}
		}.execute();
	}

	/** Redraw one row's thumbnail, e.g. after a channel was switched on or off. */
	private void rerenderThumb(final Row r) {
		final BdvStackSource<?> handle = thumbBdv;
		if (handle == null) {
			rebuildRows();
			return; // the first pass has not started yet and will draw it as it is now
		}
		new SwingWorker<Void, Void>() {
			@Override
			protected Void doInBackground() {
				r.thumb = scale(renderKeyPoint(handle.getBdvHandle().getViewerPanel(), r, true), thumbWidth, thumbHeight);
				return null;
			}

			@Override
			protected void done() {
				try {
					get();
				} catch (final Exception ex) {
					ex.printStackTrace();
				}
				rebuildRows();
			}
		}.execute();
	}

	private void renderThumbnailsInBackground() {
		new SwingWorker<Void, Row>() {
			@Override
			protected Void doInBackground() throws Exception {
				// Render thumbnails from a dedicated NON-volatile viewer: paint() then
				// blocks until each frame is fully and correctly rendered, so thumbnails
				// are never captured black or lagging the previous transform (as they do
				// on the asynchronous volatile navigation viewer).
				final BdvStackSource<?> handle = MovieViewer.show(cfg, false);
				final Window w = SwingUtilities.getWindowAncestor(handle.getBdvHandle().getViewerPanel());
				SwingUtilities.invokeLater(() -> {
					if (w != null)
						w.setVisible(false);
				});
				final ViewerPanel vp = handle.getBdvHandle().getViewerPanel();
				Thread.sleep(500);
				// kept open for re-renders; dispose() closes it
				thumbBdv = handle;
				if (!isDisplayable()) { // closed while it was opening
					SwingUtilities.invokeLater(VerifyFrame.this::dispose);
					return null;
				}

				for (int i = 0; i < rows.size(); ++i) {
					final Row r = rows.get(i);
					try {
						r.thumb = scale(renderKeyPoint(vp, r, true), thumbWidth, thumbHeight);
					} catch (final Exception ex) {
						ex.printStackTrace();
					}
					publish(r);
				}
				return null;
			}

			@Override
			protected void process(final List<Row> chunks) {
				rebuildRows();
			}

			@Override
			protected void done() {
				rebuildRows();
			}
		}.execute();
	}

	private static BufferedImage scale(final BufferedImage src, final int w, final int h) {
		final BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		final Image scaled = src.getScaledInstance(w, h, Image.SCALE_SMOOTH);
		final java.awt.Graphics2D g = dst.createGraphics();
		g.drawImage(scaled, 0, 0, null);
		g.dispose();
		return dst;
	}
}
