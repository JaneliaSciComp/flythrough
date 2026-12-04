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
import java.awt.FlowLayout;
import java.awt.Window;
import java.awt.datatransfer.DataFlavor;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.TransferHandler;
import javax.swing.filechooser.FileNameExtensionFilter;

import org.janelia.flythrough.Flythrough;
import org.janelia.flythrough.MovieConfig;
import org.janelia.flythrough.core.MovieRenderer;
import org.janelia.flythrough.core.MovieViewer;
import org.janelia.flythrough.core.MultiMovie;
import org.janelia.flythrough.core.Notify;

import bdv.util.BdvStackSource;

/**
 * Multi-volume assembly: pick several already-authored movie configs, preview
 * them tiled at a chosen key point, then render them all and tile the PNG
 * sequences into one movie. The panels fill an explicit <b>Rows</b> &times;
 * <b>Columns</b> grid in reading order and may each have their own canvas size.
 *
 * <p>Each config stays a completely independent movie; only the frame index
 * couples them. The preview is the same offscreen render path the movie uses,
 * so what you see is what gets written.</p>
 */
public class MultiFrame extends JFrame {

	private static final long serialVersionUID = 1L;

	/** Widest the preview image is shown at; the composite is scaled down to fit. */
	private static final int PREVIEW_MAX_WIDTH = 1400;

	private final List<File> files = new ArrayList<>();
	private final List<MovieConfig> cfgs = new ArrayList<>();

	/** Offscreen viewers for the preview, one per config; rebuilt when the list changes. */
	private List<BdvStackSource<?>> viewers = null;

	private final DefaultListModel<String> model = new DefaultListModel<>();
	private final JList<String> list = new JList<>(model);

	private final JSpinner keyIndex = new JSpinner(new SpinnerNumberModel(0, 0, 100000, 1));
	private final JTextField rows = new JTextField("", 3);
	private final JTextField cols = new JTextField("", 3);
	private final JLabel gridLabel = new JLabel();
	private final JLabel preview = new JLabel("add two or more configs, then press Preview", JLabel.CENTER);
	private final JTextField outPath = new JTextField(30);
	private final JLabel status = new JLabel(" ");

	private final JButton previewButton = new JButton("Preview");
	private final JButton composeButton = new JButton("Compose only");
	private final JButton renderButton = new JButton("Render all & compose");

	public MultiFrame() {
		this(java.util.Collections.emptyList());
	}

	/** Open with panels already chosen, as multi-volume authoring hands them over. */
	public MultiFrame(final List<File> configFiles) {
		this(configFiles, 0, 0, null);
	}

	/**
	 * @param gridRows grid rows, or 0 to leave the field blank for the user
	 * @param gridCols grid columns, or 0 to leave the field blank for the user
	 * @param outDir where the tiled frames go, or null to derive one from the first panel
	 */
	public MultiFrame(final List<File> configFiles, final int gridRows, final int gridCols, final File outDir) {
		super("Movie Maker – Multi-volume");
		setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
		buildUi();
		for (final File f : configFiles)
			load(f);
		if (gridRows > 0)
			rows.setText(Integer.toString(gridRows));
		if (gridCols > 0)
			cols.setText(Integer.toString(gridCols));
		if (outDir != null)
			outPath.setText(outDir.getAbsolutePath());
		refreshList();
		pack();
		setLocationRelativeTo(null);
	}

	/** Load one config into the panel list; reports and skips a file that will not parse. */
	private void load(final File f) {
		try {
			cfgs.add(MovieConfig.load(f));
			files.add(f);
			if (outPath.getText().isEmpty())
				outPath.setText(defaultOut(cfgs.get(0)).getAbsolutePath());
		} catch (final Exception ex) {
			JOptionPane.showMessageDialog(this, "Failed to load " + f + ":\n" + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
		}
	}

	private void buildUi() {
		list.setVisibleRowCount(5);

		final JButton add = new JButton("Add config…");
		add.addActionListener(e -> onAdd());
		final JButton remove = new JButton("Remove");
		remove.addActionListener(e -> onRemove());
		final JButton up = new JButton("◀");
		up.setToolTipText("Move left");
		up.addActionListener(e -> move(-1));
		final JButton down = new JButton("▶");
		down.setToolTipText("Move right");
		down.addActionListener(e -> move(1));

		final JPanel listButtons = new JPanel(new FlowLayout(FlowLayout.LEFT));
		listButtons.add(add);
		listButtons.add(remove);
		listButtons.add(up);
		listButtons.add(down);

		final JPanel north = new JPanel(new BorderLayout());
		north.setBorder(BorderFactory.createTitledBorder("Panels (left to right)"));
		north.add(new JScrollPane(list), BorderLayout.CENTER);
		north.add(listButtons, BorderLayout.SOUTH);
		installConfigDrop(list);
		installConfigDrop(north);

		preview.setOpaque(true);
		preview.setBackground(Color.DARK_GRAY);
		preview.setForeground(Color.LIGHT_GRAY);
		final JScrollPane previewScroll = new JScrollPane(preview);
		previewScroll.setBorder(BorderFactory.createTitledBorder("Preview"));

		previewButton.addActionListener(e -> onPreview());
		composeButton.addActionListener(e -> run(false));
		renderButton.addActionListener(e -> run(true));
		composeButton.setToolTipText("Tile the PNG frames already in each panel's images/ folder, without re-rendering");

		final String gridTip = "Panels fill the grid in reading order: left to right, then down. Spare cells at the end stay empty.";
		rows.setToolTipText(gridTip);
		cols.setToolTipText(gridTip);
		SetupPanel.onEdit(rows, this::updateGridLabel);
		SetupPanel.onEdit(cols, this::updateGridLabel);

		final JPanel previewBar = new JPanel(new FlowLayout(FlowLayout.LEFT));
		previewBar.add(new JLabel("Rows:"));
		previewBar.add(rows);
		previewBar.add(new JLabel("Columns:"));
		previewBar.add(cols);
		previewBar.add(gridLabel);
		previewBar.add(javax.swing.Box.createHorizontalStrut(16));
		previewBar.add(new JLabel("Key point:"));
		previewBar.add(keyIndex);
		previewBar.add(previewButton);

		final JPanel outBar = new JPanel(new FlowLayout(FlowLayout.LEFT));
		outBar.add(new JLabel("Output directory:"));
		outBar.add(outPath);
		final JButton browse = new JButton("…");
		browse.addActionListener(e -> {
			final JFileChooser chooser = new JFileChooser();
			chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
			if (!outPath.getText().isEmpty())
				chooser.setSelectedFile(new File(outPath.getText()));
			if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
				outPath.setText(chooser.getSelectedFile().getAbsolutePath());
		});
		outBar.add(browse);

		final JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
		actions.add(composeButton);
		actions.add(renderButton);
		status.setBorder(BorderFactory.createEmptyBorder(2, 8, 4, 8));

		final JPanel south = new JPanel();
		south.setLayout(new BoxLayout(south, BoxLayout.Y_AXIS));
		south.add(previewBar);
		south.add(outBar);
		south.add(actions);
		south.add(status);

		getContentPane().setLayout(new BorderLayout());
		getContentPane().add(north, BorderLayout.NORTH);
		getContentPane().add(previewScroll, BorderLayout.CENTER);
		getContentPane().add(south, BorderLayout.SOUTH);
		setPreferredSize(new java.awt.Dimension(900, 720));
	}

	// ---- panel list ----

	private void onAdd() {
		final JFileChooser chooser = new JFileChooser();
		chooser.setMultiSelectionEnabled(true);
		chooser.setFileFilter(new FileNameExtensionFilter("Movie config (*.json)", "json"));
		if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION)
			return;
		for (final File f : chooser.getSelectedFiles())
			load(f);
		refreshList();
	}

	/** Accept movie-config.json files dropped from the desktop onto {@code target}. */
	private void installConfigDrop(final JComponent target) {
		target.setTransferHandler(new TransferHandler() {
			private static final long serialVersionUID = 1L;

			@Override
			public boolean canImport(final TransferSupport s) {
				return s.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
			}

			@Override
			public boolean importData(final TransferSupport s) {
				try {
					final List<?> dropped = (List<?>) s.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
					for (final Object o : dropped)
						load((File) o);
					refreshList();
					return true;
				} catch (final Exception ex) {
					ex.printStackTrace();
					return false;
				}
			}
		});
	}

	private void onRemove() {
		final int i = list.getSelectedIndex();
		if (i < 0)
			return;
		cfgs.remove(i);
		files.remove(i);
		refreshList();
	}

	private void move(final int delta) {
		final int i = list.getSelectedIndex();
		final int j = i + delta;
		if (i < 0 || j < 0 || j >= cfgs.size())
			return;
		cfgs.add(j, cfgs.remove(i));
		files.add(j, files.remove(i));
		refreshList();
		list.setSelectedIndex(j);
	}

	/** The panel list changed, so any open preview viewers no longer match it. */
	private void refreshList() {
		closeViewers();
		model.clear();
		for (int i = 0; i < cfgs.size(); ++i)
			model.addElement(describe(i, files.get(i), cfgs.get(i)));
		updateGridLabel();
		status.setText(frameCountHint());
	}

	/**
	 * The validated column count for the current fields, or 0 after telling the
	 * user what is wrong with them.
	 */
	private int columns() {
		final int n = cfgs.size();
		try {
			return MultiMovie.checkGrid(Integer.parseInt(rows.getText().trim()),
					Integer.parseInt(cols.getText().trim()), n);
		} catch (final NumberFormatException ex) {
			JOptionPane.showMessageDialog(this, "Set the number of rows and columns first.",
					"Layout not set", JOptionPane.WARNING_MESSAGE);
		} catch (final IllegalArgumentException ex) {
			JOptionPane.showMessageDialog(this, ex.getMessage(), "Layout too small", JOptionPane.ERROR_MESSAGE);
		}
		return 0;
	}

	private void updateGridLabel() {
		gridLabel.setText(MultiAuthorFrame.gridSummary(rows.getText(), cols.getText(), cfgs.size()));
	}

	private static String describe(final int i, final File f, final MovieConfig cfg) {
		return String.format("%d:  %s   %d×%d   %d key points   %d frames",
				i, f.getName(), cfg.screenWidth, cfg.screenHeight, cfg.keyPoints.size(), totalFrames(cfg));
	}

	private static int totalFrames(final MovieConfig cfg) {
		try {
			return cfg.buildTimeline().totalFrames();
		} catch (final Exception e) {
			return 0;
		}
	}

	/**
	 * Panels are independent movies, so their lengths can differ; the composite
	 * runs as long as the longest and the others freeze. Say so up front.
	 */
	private String frameCountHint() {
		if (cfgs.size() < 2)
			return " ";
		int min = Integer.MAX_VALUE;
		int max = 0;
		for (final MovieConfig c : cfgs) {
			final int n = totalFrames(c);
			min = Math.min(min, n);
			max = Math.max(max, n);
		}
		return min == max
				? max + " frames in every panel."
				: "Panels are " + min + "–" + max + " frames long: shorter ones will freeze on their last frame.";
	}

	private static File defaultOut(final MovieConfig first) {
		final File movie = new File(first.moviePath).getAbsoluteFile();
		return new File(movie.getParentFile() == null ? movie : movie.getParentFile(), "multi");
	}

	// ---- preview ----

	private void closeViewers() {
		if (viewers == null)
			return;
		final List<BdvStackSource<?>> old = viewers;
		viewers = null;
		SwingUtilities.invokeLater(() -> {
			for (final BdvStackSource<?> v : old)
				v.getBdvHandle().close();
		});
	}

	private void onPreview() {
		if (cfgs.isEmpty()) {
			JOptionPane.showMessageDialog(this, "Add at least one config first.", "Nothing to preview", JOptionPane.WARNING_MESSAGE);
			return;
		}
		final int index = (Integer) keyIndex.getValue();
		final int columns = columns();
		if (columns == 0)
			return;
		previewButton.setEnabled(false);
		status.setText("Rendering preview…");

		new SwingWorker<BufferedImage, Void>() {
			@Override
			protected BufferedImage doInBackground() throws Exception {
				if (viewers == null) {
					// Non-volatile viewers: paint() then blocks until each frame is fully
					// rendered, so the preview is never captured black or one transform
					// behind (same reason VerifyFrame renders its thumbnails this way).
					final List<BdvStackSource<?>> vs = new ArrayList<>();
					for (final MovieConfig c : cfgs) {
						final BdvStackSource<?> v = MovieViewer.show(c, false);
						final Window w = SwingUtilities.getWindowAncestor(v.getBdvHandle().getViewerPanel());
						SwingUtilities.invokeLater(() -> {
							if (w != null)
								w.setVisible(false);
						});
						vs.add(v);
					}
					Thread.sleep(500);
					viewers = vs;
				}
				final List<BufferedImage> panels = new ArrayList<>();
				for (int i = 0; i < cfgs.size(); ++i) {
					final MovieConfig c = cfgs.get(i);
					if (c.keyPoints.isEmpty())
						throw new IllegalStateException(files.get(i).getName() + " has no key points");
					final int k = Math.min(index, c.keyPoints.size() - 1);
					panels.add(MovieRenderer.renderSingleFrame(
							viewers.get(i).getBdvHandle().getViewerPanel(),
							c.screenWidth, c.screenHeight, c.keyPoints.get(k).toTransform(),
							c.captionAtKeyPoint(k), c.captionFontSizeAtKeyPoint(k),
							c.channelWeights(c.keyPoints.get(k)), c.channelRanges(c.keyPoints.get(k))));
				}
				return MultiMovie.tile(panels, columns);
			}

			@Override
			protected void done() {
				previewButton.setEnabled(true);
				try {
					final BufferedImage full = get();
					preview.setText(null);
					preview.setIcon(new ImageIcon(MultiMovie.fit(full, PREVIEW_MAX_WIDTH)));
					status.setText(String.format("Key point %d — composite %d×%d.  %s",
							index, full.getWidth(), full.getHeight(), frameCountHint()));
				} catch (final Exception ex) {
					ex.printStackTrace();
					closeViewers();
					status.setText(" ");
					JOptionPane.showMessageDialog(MultiFrame.this, "Preview failed:\n" + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
				}
			}
		}.execute();
	}

	// ---- render / compose ----

	private void run(final boolean render) {
		if (cfgs.size() < 2) {
			JOptionPane.showMessageDialog(this, "Add at least two configs.", "Nothing to combine", JOptionPane.WARNING_MESSAGE);
			return;
		}
		if (outPath.getText().trim().isEmpty()) {
			JOptionPane.showMessageDialog(this, "Choose an output directory.", "Missing output", JOptionPane.WARNING_MESSAGE);
			return;
		}
		final String clash = Flythrough.duplicateMoviePath(cfgs);
		if (clash != null) {
			JOptionPane.showMessageDialog(this,
					"Two panels share the movie directory\n" + clash + "\nand would overwrite each other's frames.",
					"Conflicting output", JOptionPane.ERROR_MESSAGE);
			return;
		}

		final int columns = columns();
		if (columns == 0)
			return;

		final File out = new File(outPath.getText().trim());
		setBusy(true, render ? "Rendering…" : "Composing…");
		final long start = System.currentTimeMillis();

		new SwingWorker<Void, Void>() {
			@Override
			protected Void doInBackground() throws Exception {
				if (render)
					for (final MovieConfig c : cfgs)
						Flythrough.render(c);
				final File images = new File(out, "images");
				MovieRenderer.encode(images, cfgs.get(0).fps, MultiMovie.compose(Flythrough.imageDirs(cfgs), images, columns));
				return null;
			}

			@Override
			protected void done() {
				setBusy(false, " ");
				try {
					get();
					Notify.send(render ? "Render done" : "Compose done",
							cfgs.size() + " panels tiled into " + out + " in " + Notify.elapsed(start));
					JOptionPane.showMessageDialog(MultiFrame.this,
							"Wrote tiled frames to\n" + new File(out, "images"),
							"Done", JOptionPane.INFORMATION_MESSAGE);
				} catch (final Exception ex) {
					ex.printStackTrace();
					Notify.send("Render failed", ex.getMessage() + " (after " + Notify.elapsed(start) + ")");
					JOptionPane.showMessageDialog(MultiFrame.this, "Failed:\n" + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
				}
			}
		}.execute();
	}

	private void setBusy(final boolean busy, final String message) {
		renderButton.setEnabled(!busy);
		composeButton.setEnabled(!busy);
		previewButton.setEnabled(!busy);
		status.setText(message);
	}
}
