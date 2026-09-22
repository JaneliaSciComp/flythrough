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
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingWorker;

import org.janelia.flythrough.MovieConfig;
import org.janelia.flythrough.core.MovieViewer;
import org.janelia.flythrough.core.Normalization;

import bdv.util.BdvStackSource;
import net.imglib2.realtransform.AffineTransform3D;

/**
 * Stage 1b: tune the intensity range / normalization while previewing the data.
 * <b>Reload</b> rebuilds the viewer with the current values (the current view is
 * preserved); <b>OK</b> hands the viewer on to keyframe capture (Stage 2).
 */
public class IntensityFrame extends JFrame {

	private static final long serialVersionUID = 1L;

	/**
	 * The intensity controls for one volume, plus the viewer they preview into.
	 * Multi-volume authoring ({@link MultiAuthorFrame}) puts one of these per tab
	 * in a single window, so every panel can be tuned against the others.
	 */
	public static class IntensityForm extends JPanel {

		private static final long serialVersionUID = 1L;

		private final MovieConfig cfg;
		private BdvStackSource<?> bdv;
		/** Re-applied after each reload, which arrives with a fresh, unnamed window. */
		private final String windowTitle;

		private final JComboBox<Normalization> normalization = new JComboBox<>(Normalization.values());
		private final JTextField claheSlope = new JTextField(8);
		private final JTextField histogramMin = new JTextField(8);
		private final JTextField histogramMax = new JTextField(8);
		private final JComboBox<String> invert = new JComboBox<>(new String[]{"no", "yes"});
		private final JTextField screenWidth = new JTextField(6);
		private final JTextField screenHeight = new JTextField(6);
		private final JButton resizeButton = new JButton("Apply size");
		private final JButton reloadButton = new JButton("Reload preview");

		/** Field values the currently displayed preview was built from. */
		private String loadedSig;
		private boolean reloading = false;

		public IntensityForm(final MovieConfig cfg, final BdvStackSource<?> bdv) {
			this(cfg, bdv, null);
		}

		/** @param windowTitle name for the viewer window, or null to leave it alone */
		public IntensityForm(final MovieConfig cfg, final BdvStackSource<?> bdv, final String windowTitle) {
			this.cfg = cfg;
			this.bdv = bdv;
			this.windowTitle = windowTitle;
			MovieViewer.setWindowTitle(bdv, windowTitle);
			normalization.setSelectedItem(cfg.normalizationEnum());
			claheSlope.setText(Float.toString(cfg.claheSlope));
			histogramMin.setText(Integer.toString(cfg.histogramMin));
			histogramMax.setText(Integer.toString(cfg.histogramMax));
			invert.setSelectedItem(cfg.invert ? "yes" : "no");
			screenWidth.setText(Integer.toString(cfg.screenWidth));
			screenHeight.setText(Integer.toString(cfg.screenHeight));
			loadedSig = sig();

			setLayout(new GridBagLayout());
			final GridBagConstraints c = new GridBagConstraints();
			c.insets = new Insets(3, 5, 3, 5);
			c.anchor = GridBagConstraints.WEST;
			int row = 0;
			row = SetupPanel.addRow(this, c, row, "Normalization:", normalization);
			row = SetupPanel.addRow(this, c, row, "CLAHE slope:", claheSlope);
			row = SetupPanel.addRow(this, c, row, "Histogram clip min (16-bit):", histogramMin);
			row = SetupPanel.addRow(this, c, row, "Histogram clip max (16-bit):", histogramMax);
			row = SetupPanel.addRow(this, c, row, "Invert intensities:", invert);

			// the canvas size is what the movie is rendered at, so it is worth being
			// able to judge it against the live preview (and against the other panels)
			final JPanel size = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
			size.add(screenWidth);
			size.add(new JLabel("×"));
			size.add(screenHeight);
			resizeButton.setToolTipText("Resize the viewer to this canvas size — no reload needed");
			resizeButton.addActionListener(e -> commitSize());
			size.add(resizeButton);
			row = SetupPanel.addRow(this, c, row, "Screen size:", size);

			reloadButton.addActionListener(e -> reload(null));
			final JPanel buttons = new JPanel();
			buttons.add(reloadButton);
			row = SetupPanel.addRow(this, c, row, "", buttons);
		}

		/**
		 * The viewer currently on screen. {@link #reload} replaces it, so anything
		 * holding on to it must re-read this rather than cache what it first saw.
		 */
		public BdvStackSource<?> viewer() {
			return bdv;
		}

		/** True if the fields have been edited since the displayed preview was built. */
		public boolean needsReload() {
			return !sig().equals(loadedSig);
		}

		public boolean isReloading() {
			return reloading;
		}

		/**
		 * Rebuild the viewer with the current values, keeping the current view, then
		 * run {@code whenDone} (which may be null). A no-op while a reload is in
		 * flight, so a double click cannot leave two viewers on screen.
		 */
		public void reload(final Runnable whenDone) {
			if (reloading)
				return;
			try {
				apply();
			} catch (final NumberFormatException ex) {
				JOptionPane.showMessageDialog(this, "Please check numeric fields: " + ex.getMessage(),
						"Invalid input", JOptionPane.ERROR_MESSAGE);
				return;
			}

			// keep the current view across the reload
			final AffineTransform3D view = new AffineTransform3D();
			bdv.getBdvHandle().getViewerPanel().state().getViewerTransform(view);
			final BdvStackSource<?> old = bdv;

			reloading = true;
			reloadButton.setEnabled(false);
			reloadButton.setText("Reloading…");

			new SwingWorker<BdvStackSource<?>, Void>() {
				@Override
				protected BdvStackSource<?> doInBackground() throws Exception {
					return MovieViewer.show(cfg, true);
				}

				@Override
				protected void done() {
					reloading = false;
					reloadButton.setEnabled(true);
					reloadButton.setText("Reload preview");
					try {
						bdv = get();
						bdv.getBdvHandle().getViewerPanel().state().setViewerTransform(view);
						old.getBdvHandle().close();
						MovieViewer.applyCanvasSize(bdv, cfg.screenWidth, cfg.screenHeight);
						MovieViewer.setWindowTitle(bdv, windowTitle);
						loadedSig = sig();
					} catch (final Exception ex) {
						ex.printStackTrace();
						JOptionPane.showMessageDialog(IntensityForm.this, "Reload failed:\n" + ex.getMessage(),
								"Error", JOptionPane.ERROR_MESSAGE);
						bdv = old;
					}
					if (whenDone != null)
						whenDone.run();
				}
			}.execute();
		}

		/**
		 * Push the size fields into the config and resize the viewer to match.
		 * Reports a bad value and returns false rather than throwing, so callers can
		 * simply refuse to move on.
		 */
		public boolean commitSize() {
			try {
				applySize();
				return true;
			} catch (final NumberFormatException ex) {
				JOptionPane.showMessageDialog(this, "Please check the screen size: " + ex.getMessage(),
						"Invalid input", JOptionPane.ERROR_MESSAGE);
				return false;
			}
		}

		private void applySize() {
			final int w = Integer.parseInt(screenWidth.getText().trim());
			final int h = Integer.parseInt(screenHeight.getText().trim());
			if (w < 1 || h < 1)
				throw new NumberFormatException("width and height must be positive");
			cfg.screenWidth = w;
			cfg.screenHeight = h;
			MovieViewer.applyCanvasSize(bdv, w, h);
		}

		/**
		 * The field values, as a single string, to detect edits since the last
		 * preview. The screen size is deliberately absent: it is applied live and
		 * needs no rebuild of the source.
		 */
		private String sig() {
			return normalization.getSelectedItem() + "|" + claheSlope.getText().trim() + "|"
					+ histogramMin.getText().trim() + "|" + histogramMax.getText().trim() + "|" + invert.getSelectedItem();
		}

		/** Push the fields into the config. */
		private void apply() {
			applySize();
			cfg.normalization = ((Normalization) normalization.getSelectedItem()).name();
			cfg.claheSlope = Float.parseFloat(claheSlope.getText().trim());
			cfg.histogramMin = Integer.parseInt(histogramMin.getText().trim());
			cfg.histogramMax = Integer.parseInt(histogramMax.getText().trim());
			cfg.invert = "yes".equals(invert.getSelectedItem());
			if (cfg.histogramMin >= cfg.histogramMax)
				throw new NumberFormatException("clip min must be < clip max");
		}
	}

	private final MovieConfig cfg;
	private final IntensityForm form;
	private final JButton okButton = new JButton("OK → Navigate");

	public IntensityFrame(final MovieConfig cfg, final BdvStackSource<?> bdv) {
		super("Movie Maker – Intensity / CLAHE");
		this.cfg = cfg;
		this.form = new IntensityForm(cfg, bdv);
		setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);

		final JLabel help = new JLabel("<html>Adjust the values, press <b>Reload preview</b> to see them,<br>"
				+ "then <b>OK</b> to move on to key point capture.</html>");
		help.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

		okButton.addActionListener(e -> onOk());
		final JPanel south = new JPanel();
		south.add(okButton);

		getContentPane().setLayout(new BorderLayout());
		getContentPane().add(help, BorderLayout.NORTH);
		getContentPane().add(form, BorderLayout.CENTER);
		getContentPane().add(south, BorderLayout.SOUTH);
		pack();
		setLocationRelativeTo(null);
	}

	private void onOk() {
		if (form.isReloading())
			return;
		if (!form.commitSize())
			return;
		if (form.needsReload()) {
			JOptionPane.showMessageDialog(this,
					"Values changed since the last preview – reloading.\nPress OK again once it looks right.",
					"Not previewed yet", JOptionPane.INFORMATION_MESSAGE);
			form.reload(null);
			return;
		}
		new NavigatorFrame(cfg, form.viewer()).setVisible(true);
		setVisible(false);
		dispose();
	}
}
