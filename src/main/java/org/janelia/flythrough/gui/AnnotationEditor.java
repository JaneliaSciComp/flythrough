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

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import javax.swing.AbstractAction;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JColorChooser;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SpinnerNumberModel;

import org.janelia.flythrough.core.Annotation;

/**
 * Lay out a key point's labels and arrows on its rendered frame. Drag a label
 * to move it together with its arrow; drag an arrow's round handles to move its
 * tail or tip on their own.
 */
public class AnnotationEditor extends JDialog {

	private static final long serialVersionUID = 1L;
	/** Grab distance for handles and arrows, in screen pixels. */
	private static final double GRAB = 9;

	private final BufferedImage frame;
	private final List<Annotation> list = new ArrayList<>();
	private final double scale;
	private Annotation selected;
	private boolean ok;

	private final JTextField text = new JTextField(22);
	private final JSpinner size = new JSpinner(new SpinnerNumberModel(0, 0, 400, 2));
	private final JCheckBox bold = new JCheckBox("Bold");
	private final JCheckBox arrow = new JCheckBox("Arrow");
	private final JButton color = new JButton("Color…");
	private final JButton delete = new JButton("Delete");
	/** Set while the fields are being filled from the selection, so they don't write back. */
	private boolean syncing;
	private final Canvas canvas;

	/**
	 * Edit copies of {@code current} over {@code frame} (a full-size render of the
	 * key point). Returns the new list, or null if the dialog was cancelled.
	 */
	public static List<Annotation> edit(final Window owner, final String title, final BufferedImage frame, final List<Annotation> current) {
		final AnnotationEditor d = new AnnotationEditor(owner, title, frame, current);
		d.setVisible(true); // modal
		return d.ok ? d.list : null;
	}

	private AnnotationEditor(final Window owner, final String title, final BufferedImage frame, final List<Annotation> current) {
		super(owner, title, ModalityType.APPLICATION_MODAL);
		this.frame = frame;
		if (current != null)
			for (final Annotation a : current)
				list.add(a.copy());
		final Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
		scale = Math.min(1, Math.min((screen.width - 80.0) / frame.getWidth(), (screen.height - 220.0) / frame.getHeight()));
		canvas = new Canvas(); // sizes itself from the frame and scale, so only now

		final JButton add = new JButton("Add label");
		add.addActionListener(e -> addLabel());
		delete.addActionListener(e -> deleteSelected());
		size.setToolTipText("Font size in pixels at 720p; 0 for the default (32)");
		SetupPanel.onEdit(text, () -> edit(a -> a.text = text.getText()));
		size.addChangeListener(e -> edit(a -> a.fontSize = (Integer) size.getValue()));
		bold.addActionListener(e -> edit(a -> a.bold = bold.isSelected()));
		arrow.addActionListener(e -> edit(a -> a.arrow = arrow.isSelected() ? defaultArrow(a) : null));
		color.setToolTipText("Text color (arrows stay white)");
		color.addActionListener(e -> {
			if (selected == null)
				return;
			final Color c = JColorChooser.showDialog(this, "Text color", selected.textColor());
			if (c != null) {
				edit(a -> a.color = String.format("#%06x", c.getRGB() & 0xffffff));
				select(selected); // refresh the swatch
			}
		});

		final JPanel tools = new JPanel(new FlowLayout(FlowLayout.LEFT));
		tools.add(add);
		tools.add(new JLabel("text:"));
		tools.add(text);
		tools.add(new JLabel("size:"));
		tools.add(size);
		tools.add(bold);
		tools.add(color);
		tools.add(arrow);
		tools.add(delete);

		final JButton okButton = new JButton("OK");
		okButton.addActionListener(e -> {
			ok = true;
			dispose();
		});
		final JButton cancel = new JButton("Cancel");
		cancel.addActionListener(e -> dispose());
		final JPanel south = new JPanel(new BorderLayout());
		south.add(new JLabel("  Drag a label to move it with its arrow; drag the round handles to move an arrow's ends. "
				+ "Shown while the movie holds on this key point."), BorderLayout.CENTER);
		final JPanel buttons = new JPanel();
		buttons.add(cancel);
		buttons.add(okButton);
		south.add(buttons, BorderLayout.EAST);

		getContentPane().add(tools, BorderLayout.NORTH);
		getContentPane().add(canvas, BorderLayout.CENTER);
		getContentPane().add(south, BorderLayout.SOUTH);
		getRootPane().setDefaultButton(okButton);
		select(list.isEmpty() ? null : list.get(0));
		pack();
		setLocationRelativeTo(owner);
	}

	private interface Change {
		void apply(Annotation a);
	}

	private void edit(final Change c) {
		if (syncing || selected == null)
			return;
		c.apply(selected);
		canvas.repaint();
	}

	private void select(final Annotation a) {
		selected = a;
		syncing = true;
		text.setText(a == null ? "" : a.text);
		size.setValue(a == null ? 0 : a.fontSize);
		bold.setSelected(a == null || a.bold);
		arrow.setSelected(a != null && a.arrow != null);
		color.setIcon(a == null ? null : swatch(a.textColor()));
		syncing = false;
		for (final JComponent c : new JComponent[]{text, size, bold, color, arrow, delete})
			c.setEnabled(a != null);
		canvas.repaint();
	}

	private static Icon swatch(final Color c) {
		final BufferedImage img = new BufferedImage(14, 14, BufferedImage.TYPE_INT_RGB);
		final Graphics2D g = img.createGraphics();
		g.setColor(c);
		g.fillRect(0, 0, 14, 14);
		g.setColor(Color.GRAY);
		g.drawRect(0, 0, 13, 13);
		g.dispose();
		return new ImageIcon(img);
	}

	private void addLabel() {
		final double cx = frame.getWidth() / 2.0, cy = frame.getHeight() / 2.0;
		final Annotation a = new Annotation("Label", cx, cy - frame.getHeight() / 8.0, null);
		a.arrow = defaultArrow(a);
		list.add(a);
		select(a);
		text.requestFocusInWindow();
		text.selectAll();
	}

	/** An arrow pointing down from just under the text. */
	private double[] defaultArrow(final Annotation a) {
		final Rectangle2D b = a.textBounds(frame.getHeight());
		final double top = b.getMaxY() + frame.getHeight() / 70.0;
		return new double[]{a.x, top, a.x, top + frame.getHeight() / 8.0};
	}

	private void deleteSelected() {
		if (selected == null)
			return;
		list.remove(selected);
		select(null);
	}

	/** The frame, with the annotations drawn exactly as the renderer draws them, and the selection marked. */
	private class Canvas extends JComponent {
		private static final long serialVersionUID = 1L;

		private static final int NONE = 0, MOVE = 1, TAIL = 2, TIP = 3;
		private int mode = NONE;
		private double lastX, lastY;

		Canvas() {
			setPreferredSize(new Dimension((int) Math.round(frame.getWidth() * scale), (int) Math.round(frame.getHeight() * scale)));
			setFocusable(true);
			final MouseAdapter ma = new MouseAdapter() {
				@Override
				public void mousePressed(final MouseEvent e) {
					requestFocusInWindow();
					press(e.getX() / scale, e.getY() / scale);
				}

				@Override
				public void mouseDragged(final MouseEvent e) {
					drag(e.getX() / scale, e.getY() / scale);
				}

				@Override
				public void mouseReleased(final MouseEvent e) {
					mode = NONE;
				}
			};
			addMouseListener(ma);
			addMouseMotionListener(ma);
			for (final int key : new int[]{KeyEvent.VK_DELETE, KeyEvent.VK_BACK_SPACE})
				getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(key, 0), "delete");
			getActionMap().put("delete", new AbstractAction() {
				private static final long serialVersionUID = 1L;

				@Override
				public void actionPerformed(final java.awt.event.ActionEvent e) {
					deleteSelected();
				}
			});
		}

		/** Pick, in order: the selected arrow's handles, any arrow's handles, any label's text or shaft (topmost first). */
		private void press(final double x, final double y) {
			lastX = x;
			lastY = y;
			final double r = GRAB / scale;
			final List<Annotation> order = new ArrayList<>(list);
			if (selected != null) {
				order.remove(selected);
				order.add(selected);
			}
			for (int i = order.size() - 1; i >= 0; --i) {
				final Annotation a = order.get(i);
				if (a.arrow == null)
					continue;
				if (Math.hypot(x - a.arrow[2], y - a.arrow[3]) <= r) {
					pick(a, TIP);
					return;
				}
				if (Math.hypot(x - a.arrow[0], y - a.arrow[1]) <= r) {
					pick(a, TAIL);
					return;
				}
			}
			for (int i = order.size() - 1; i >= 0; --i) {
				final Annotation a = order.get(i);
				final Rectangle2D b = a.textBounds(frame.getHeight());
				final boolean onText = new Rectangle2D.Double(b.getX() - r, b.getY() - r, b.getWidth() + 2 * r, b.getHeight() + 2 * r).contains(x, y);
				final boolean onShaft = a.arrow != null
						&& new java.awt.geom.Line2D.Double(a.arrow[0], a.arrow[1], a.arrow[2], a.arrow[3]).ptSegDist(x, y) <= r;
				if (onText || onShaft) {
					pick(a, MOVE);
					return;
				}
			}
			mode = NONE;
			select(null);
		}

		private void pick(final Annotation a, final int how) {
			mode = how;
			if (a != selected)
				select(a);
		}

		private void drag(final double x, final double y) {
			if (selected == null || mode == NONE)
				return;
			final double dx = x - lastX, dy = y - lastY;
			lastX = x;
			lastY = y;
			if (mode == MOVE) {
				selected.x += dx;
				selected.y += dy;
				if (selected.arrow != null)
					for (int i = 0; i < 4; ++i)
						selected.arrow[i] += i % 2 == 0 ? dx : dy;
			} else if (mode == TAIL) {
				selected.arrow[0] = x;
				selected.arrow[1] = y;
			} else {
				selected.arrow[2] = x;
				selected.arrow[3] = y;
			}
			repaint();
		}

		@Override
		protected void paintComponent(final Graphics g0) {
			final BufferedImage img = new BufferedImage(frame.getWidth(), frame.getHeight(), BufferedImage.TYPE_INT_RGB);
			final Graphics2D ig = img.createGraphics();
			ig.drawImage(frame, 0, 0, null);
			Annotation.drawAll(ig, list, frame.getWidth(), frame.getHeight());
			ig.dispose();

			final Graphics2D g = (Graphics2D) g0;
			g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
			g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			g.drawImage(img, 0, 0, getWidth(), getHeight(), null);
			if (selected == null)
				return;

			g.setColor(new Color(255, 200, 0));
			g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10, new float[]{5, 4}, 0));
			final Rectangle2D b = selected.textBounds(frame.getHeight());
			g.draw(new Rectangle2D.Double(b.getX() * scale - 3, b.getY() * scale - 3, b.getWidth() * scale + 6, b.getHeight() * scale + 6));
			if (selected.arrow != null) {
				g.setStroke(new BasicStroke(2f));
				for (int i = 0; i < 4; i += 2)
					g.draw(new Ellipse2D.Double(selected.arrow[i] * scale - 6, selected.arrow[i + 1] * scale - 6, 12, 12));
			}
		}
	}
}
