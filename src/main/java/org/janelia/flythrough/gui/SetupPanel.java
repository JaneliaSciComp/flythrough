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
import java.awt.datatransfer.DataFlavor;
import java.io.File;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingWorker;
import javax.swing.TransferHandler;

import org.janelia.flythrough.MovieConfig;
import org.janelia.flythrough.core.DatasetDefaults;
import org.janelia.flythrough.core.MovieViewer;
import org.janelia.flythrough.core.ViewTransforms;

import bdv.util.BdvStackSource;

/**
 * Stage 1: collect the dataset, output and canvas parameters, then open the data
 * in a BigDataViewer window for intensity tuning (Stage 1b). Intensity /
 * normalization defaults come from {@link MovieConfig} and are edited there.
 */
public class SetupPanel extends JFrame {

	private static final long serialVersionUID = 1L;

	/**
	 * Everything that describes one movie except its timing: where the data is,
	 * where its frames go, how it is scaled, and how big its canvas is. Shared by
	 * the single-movie setup and by each panel of the multi-volume setup
	 * ({@link MultiAuthorFrame}), where panels may differ in size — only the
	 * output directory, the FPS and the grid layout are common to all of them.
	 */
	public static class DatasetForm extends JPanel {

		private static final long serialVersionUID = 1L;

		private final JTextField dataPath = new JTextField(36);
		private final JTextField dataGroup = new JTextField("", 36);
		private final JComboBox<String> scalePrefix = new JComboBox<>(new String[]{"", "s"});
		private final JTextField moviePath = new JTextField(36);
		private final JTextField expansionFactor = new JTextField("1.0", 8);
		private final JTextField voxelSize = new JTextField("", 12);
		private final JCheckBox reflectAcrossX = new JCheckBox("across x axis");
		private final JCheckBox reflectAcrossY = new JCheckBox("across y axis");
		private final JTextField rotationDegrees = new JTextField("0", 6);
		private final JTextField screenWidth = new JTextField("", 8);
		private final JTextField screenHeight = new JTextField("", 8);

		/** False for a multi-volume panel: its directory is a subfolder of the shared root. */
		private final boolean ownMoviePath;

		public DatasetForm() {
			this(true);
		}

		public DatasetForm(final boolean ownMoviePath) {
			this.ownMoviePath = ownMoviePath;
			setLayout(new GridBagLayout());
			final GridBagConstraints c = new GridBagConstraints();
			c.insets = new Insets(3, 5, 3, 5);
			c.anchor = GridBagConstraints.WEST;
			int row = 0;
			row = addRow(this, c, row, "Data path (N5 / OME-Zarr):", browseField(dataPath, true));
			row = addRow(this, c, row, "Data group (blank for root):", dataGroup);
			row = addRow(this, c, row, "Scale prefix (\"\"=OME-Zarr, \"s\"=N5):", scalePrefix);
			if (ownMoviePath)
				row = addRow(this, c, row, "Movie output directory:", browseField(moviePath, false));
			row = addRow(this, c, row, "Expansion factor:", expansionFactor);
			voxelSize.setToolTipText("<html>Overrides the dataset's <i>multiscales</i> voxel size for the scale bar.<br>"
					+ "One number (isotropic) or three (x y z), optional unit:<br>"
					+ "<tt>535 nm</tt> &nbsp; <tt>0.535</tt> &nbsp; <tt>0.2 0.2 0.5 micrometer</tt></html>");
			row = addRow(this, c, row, "Voxel size (blank = from metadata):", voxelSize);

			// orientation rides on the source transform, so it turns the data, not the
			// camera, and stays valid if key points were already captured
			final JPanel reflect = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
			reflect.add(reflectAcrossX);
			reflect.add(reflectAcrossY);
			reflect.setToolTipText("<html>Mirror the volume about its centre, before any rotation.<br>"
					+ "The named axis is the mirror line: <b>across x axis</b> flips top↔bottom,<br>"
					+ "<b>across y axis</b> flips left↔right.</html>");
			row = addRow(this, c, row, "Reflect:", reflect);
			rotationDegrees.setToolTipText("Clockwise in-plane rotation about the volume centre, in degrees. Applied after the reflections.");
			row = addRow(this, c, row, "Rotation (degrees, CW):", rotationDegrees);
			final String sizeTip = "Blank uses the dataset's X:Y aspect ratio, at "
					+ DatasetDefaults.TARGET_LONGEST_SIDE + " px on the longest side.";
			screenWidth.setToolTipText(sizeTip);
			screenHeight.setToolTipText(sizeTip);
			row = addRow(this, c, row, "Screen width (blank = from data):", screenWidth);
			row = addRow(this, c, row, "Screen height (blank = from data):", screenHeight);
		}

		/**
		 * Swing does not propagate enablement to children, but locking this form
		 * once its viewers are open has to actually lock the fields.
		 */
		@Override
		public void setEnabled(final boolean enabled) {
			super.setEnabled(enabled);
			for (final java.awt.Component child : getComponents())
				setEnabledDeep(child, enabled);
		}

		private static void setEnabledDeep(final java.awt.Component c, final boolean enabled) {
			c.setEnabled(enabled);
			if (c instanceof java.awt.Container)
				for (final java.awt.Component child : ((java.awt.Container) c).getComponents())
					setEnabledDeep(child, enabled);
		}

		/** Push the fields into {@code cfg}; throws if a numeric field does not parse. */
		public void readInto(final MovieConfig cfg) {
			cfg.dataPath = dataPath.getText().trim();
			cfg.dataGroup = dataGroup.getText().trim();
			cfg.scalePrefix = (String) scalePrefix.getSelectedItem();
			if (ownMoviePath)
				cfg.moviePath = moviePath.getText().trim();
			cfg.expansionFactor = Double.parseDouble(expansionFactor.getText().trim());
			cfg.voxelSize = voxelSize.getText().trim();
			cfg.reflectAcrossX = reflectAcrossX.isSelected();
			cfg.reflectAcrossY = reflectAcrossY.isSelected();
			final String deg = rotationDegrees.getText().trim();
			cfg.rotationDegrees = deg.isEmpty() ? 0.0 : Double.parseDouble(deg);
			cfg.screenWidth = autoOrInt(screenWidth);
			cfg.screenHeight = autoOrInt(screenHeight);
		}

		/** Show {@code cfg}'s values, for editing a saved movie. */
		public void loadFrom(final MovieConfig cfg) {
			dataPath.setText(nullToEmpty(cfg.dataPath));
			dataGroup.setText(nullToEmpty(cfg.dataGroup));
			scalePrefix.setSelectedItem(nullToEmpty(cfg.scalePrefix));
			if (ownMoviePath)
				moviePath.setText(nullToEmpty(cfg.moviePath));
			expansionFactor.setText(Double.toString(cfg.expansionFactor));
			voxelSize.setText(nullToEmpty(cfg.voxelSize));
			reflectAcrossX.setSelected(cfg.reflectAcrossX);
			reflectAcrossY.setSelected(cfg.reflectAcrossY);
			rotationDegrees.setText(Double.toString(cfg.rotationDegrees));
			screenWidth.setText(cfg.screenWidth > 0 ? Integer.toString(cfg.screenWidth) : "");
			screenHeight.setText(cfg.screenHeight > 0 ? Integer.toString(cfg.screenHeight) : "");
		}

		private static String nullToEmpty(final String s) {
			return s == null ? "" : s;
		}

		/** A blank size field means "work it out from the data"; {@link DatasetDefaults} fills it in. */
		private static int autoOrInt(final JTextField f) {
			final String t = f.getText().trim();
			return t.isEmpty() ? 0 : Integer.parseInt(t);
		}

		/** Null if the paths are filled in, otherwise what is missing. */
		public String missingPaths() {
			if (dataPath.getText().trim().isEmpty())
				return "data path";
			if (ownMoviePath && moviePath.getText().trim().isEmpty())
				return "movie output directory";
			return null;
		}

		public String dataPathText() {
			return dataPath.getText().trim();
		}

		/** Accept a file/folder dropped from the desktop; directory-only fields take the parent of a dropped file. */
		private static void installDrop(final JTextField field, final boolean filesAndDirs) {
			field.setTransferHandler(new TransferHandler() {
				private static final long serialVersionUID = 1L;

				@Override
				public boolean canImport(final TransferSupport s) {
					return s.isDataFlavorSupported(DataFlavor.javaFileListFlavor)
							|| s.isDataFlavorSupported(DataFlavor.stringFlavor);
				}

				@Override
				public boolean importData(final TransferSupport s) {
					try {
						if (s.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
							final List<?> files = (List<?>) s.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
							if (files.isEmpty())
								return false;
							File f = (File) files.get(0);
							if (!filesAndDirs && !f.isDirectory() && f.getParentFile() != null)
								f = f.getParentFile();
							field.setText(f.getAbsolutePath());
						} else {
							field.setText(((String) s.getTransferable().getTransferData(DataFlavor.stringFlavor)).trim());
						}
						return true;
					} catch (final Exception ex) {
						ex.printStackTrace();
						return false;
					}
				}
			});
		}
	}

	/** Run {@code r} whenever the field's text changes. */
	static void onEdit(final JTextField field, final Runnable r) {
		field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
			@Override
			public void insertUpdate(final javax.swing.event.DocumentEvent e) {
				r.run();
			}

			@Override
			public void removeUpdate(final javax.swing.event.DocumentEvent e) {
				r.run();
			}

			@Override
			public void changedUpdate(final javax.swing.event.DocumentEvent e) {
				r.run();
			}
		});
	}

	/**
	 * Accept files dropped from the desktop, or dropped text treated as a path or
	 * glob, and hand the matches to {@code onFiles}. Unlike the single-field drop,
	 * this keeps every file in the drop.
	 */
	static void installFilesDrop(final JTextField field, final java.util.function.Consumer<List<File>> onFiles) {
		field.setTransferHandler(new TransferHandler() {
			private static final long serialVersionUID = 1L;

			@Override
			public boolean canImport(final TransferSupport s) {
				return s.isDataFlavorSupported(DataFlavor.javaFileListFlavor)
						|| s.isDataFlavorSupported(DataFlavor.stringFlavor);
			}

			@Override
			public boolean importData(final TransferSupport s) {
				try {
					if (s.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
						final List<?> dropped = (List<?>) s.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
						final List<File> files = new java.util.ArrayList<>();
						for (final Object o : dropped)
							files.add((File) o);
						files.sort((a, b) -> MovieConfig.naturalCompare(a.getAbsolutePath(), b.getAbsolutePath()));
						if (files.size() == 1)
							field.setText(files.get(0).getAbsolutePath());
						else
							field.setText(files.size() + " files dropped");
						onFiles.accept(files);
					} else {
						final String text = ((String) s.getTransferable().getTransferData(DataFlavor.stringFlavor)).trim();
						field.setText(text);
						onFiles.accept(MovieConfig.matching(text));
					}
					return true;
				} catch (final Exception ex) {
					ex.printStackTrace();
					return false;
				}
			}
		});
	}

	/** A path field with a browse button and desktop drag-and-drop. */
	static JPanel browseField(final JTextField field, final boolean filesAndDirs) {
		DatasetForm.installDrop(field, filesAndDirs);
		final JPanel p = new JPanel(new BorderLayout(4, 0));
		p.add(field, BorderLayout.CENTER);
		final JButton browse = new JButton("…");
		browse.addActionListener(e -> {
			final JFileChooser chooser = new JFileChooser();
			chooser.setFileSelectionMode(filesAndDirs ? JFileChooser.FILES_AND_DIRECTORIES : JFileChooser.DIRECTORIES_ONLY);
			if (!field.getText().isEmpty())
				chooser.setSelectedFile(new File(field.getText()));
			if (chooser.showOpenDialog(p) == JFileChooser.APPROVE_OPTION)
				field.setText(chooser.getSelectedFile().getAbsolutePath());
		});
		p.add(browse, BorderLayout.EAST);
		return p;
	}

	private final DatasetForm dataset = new DatasetForm();
	private final JTextField fps = new JTextField("60", 8);

	private final JButton startButton = new JButton("Start → Intensity");
	private final JTextField editPattern = new JTextField(30);
	private final JButton editButton = new JButton("Edit");
	private final JButton multiButton = new JButton("New multi-volume…");
	private final JButton combineButton = new JButton("Combine configs…");

	/**
	 * The config being edited, or null for a new movie. Editing reuses it rather
	 * than building a fresh one, so its key points and timing survive the trip
	 * back through the authoring stages.
	 */
	private MovieConfig editing = null;

	public SetupPanel() {
		super("Movie Maker – Setup");
		setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
		buildUi();
		pack();
		setLocationRelativeTo(null);
	}

	private void buildUi() {
		final JPanel canvas = new JPanel(new GridBagLayout());
		final GridBagConstraints c = new GridBagConstraints();
		c.insets = new Insets(3, 5, 3, 5);
		c.anchor = GridBagConstraints.WEST;
		addRow(canvas, c, 0, "FPS (for playback):", fps);

		final JPanel form = new JPanel();
		form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
		form.add(dataset);
		form.add(canvas);

		startButton.addActionListener(e -> onStart());

		final String editTip = "<html>Drop saved <tt>movie-config.json</tt> files here, or type a path or glob:<br>"
				+ "<tt>~/movies/one/movie-config.json</tt><br>"
				+ "<tt>~/movies/big/panel-*/movie-config.json</tt><br>"
				+ "One file is edited here; several open the multi-volume editor.</html>";
		editPattern.setToolTipText(editTip);
		editButton.setToolTipText(editTip);
		installFilesDrop(editPattern, this::onEditFiles);
		editPattern.addActionListener(e -> onEditPattern());
		editButton.addActionListener(e -> onEditPattern());
		multiButton.setToolTipText("Author several volumes together, side by side, from scratch");
		multiButton.addActionListener(e -> new MultiAuthorFrame().setVisible(true));
		combineButton.setToolTipText("Tile movie configs you have already authored into one side-by-side movie");
		combineButton.addActionListener(e -> new MultiFrame().setVisible(true));

		final JPanel edit = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
		edit.setBorder(BorderFactory.createTitledBorder("Edit saved config(s) — drop files, or type a path / glob"));
		edit.add(editPattern);
		edit.add(editButton);

		final JPanel buttons = new JPanel();
		buttons.add(startButton);
		buttons.add(multiButton);
		buttons.add(combineButton);

		final JPanel south = new JPanel();
		south.setLayout(new BoxLayout(south, BoxLayout.Y_AXIS));
		south.add(edit);
		south.add(buttons);

		getContentPane().setLayout(new BorderLayout());
		getContentPane().add(form, BorderLayout.CENTER);
		getContentPane().add(south, BorderLayout.SOUTH);
	}

	static int addRow(final JPanel form, final GridBagConstraints c, final int row, final String label, final java.awt.Component field) {
		c.gridx = 0;
		c.gridy = row;
		c.fill = GridBagConstraints.NONE;
		c.weightx = 0;
		form.add(new JLabel(label), c);
		c.gridx = 1;
		c.fill = GridBagConstraints.HORIZONTAL;
		c.weightx = 1;
		form.add(field, c);
		return row + 1;
	}

	private MovieConfig readConfig() {
		// keep editing the loaded config, so its key points and timing survive
		final MovieConfig cfg = editing != null ? editing : new MovieConfig();
		dataset.readInto(cfg);
		cfg.fps = Integer.parseInt(fps.getText().trim());
		// a key point absorbs the source orientation, so re-orienting an edited movie
		// has to turn the captured views too or it would silently do nothing
		cfg.applyOrientationToKeyPoints();
		return cfg;
	}

	private void onEditPattern() {
		try {
			onEditFiles(MovieConfig.matching(editPattern.getText()));
		} catch (final Exception ex) {
			ex.printStackTrace();
			JOptionPane.showMessageDialog(this, "Could not expand that path:\n" + ex.getMessage(),
					"Error", JOptionPane.ERROR_MESSAGE);
		}
	}

	/**
	 * Edit the given configs: one here, several in the multi-volume editor (a glob
	 * over a movie's {@code panel-*} folders naturally picks up all of them).
	 */
	private void onEditFiles(final List<File> files) {
		if (files == null || files.isEmpty()) {
			JOptionPane.showMessageDialog(this, "No config files matched.", "Nothing to edit", JOptionPane.WARNING_MESSAGE);
			return;
		}
		if (files.size() > 1) {
			new MultiAuthorFrame(files).setVisible(true);
			return;
		}

		final File f = files.get(0);
		try {
			final MovieConfig cfg = MovieConfig.load(f);
			editing = cfg;
			dataset.loadFrom(cfg);
			fps.setText(Integer.toString(cfg.fps));
			editPattern.setText(f.getAbsolutePath());
			setTitle("Movie Maker – Setup (editing " + f.getName() + ": "
					+ cfg.keyPoints.size() + " key point(s))");
		} catch (final Exception ex) {
			ex.printStackTrace();
			JOptionPane.showMessageDialog(this, "Failed to load " + f + ":\n" + ex.getMessage(),
					"Error", JOptionPane.ERROR_MESSAGE);
		}
	}

	private void onStart() {
		final MovieConfig cfg;
		try {
			cfg = readConfig();
		} catch (final NumberFormatException ex) {
			JOptionPane.showMessageDialog(this, "Please check numeric fields: " + ex.getMessage(), "Invalid input", JOptionPane.ERROR_MESSAGE);
			return;
		}
		final String missing = dataset.missingPaths();
		if (missing != null) {
			JOptionPane.showMessageDialog(this, "Please fill in the " + missing + ".", "Missing input", JOptionPane.ERROR_MESSAGE);
			return;
		}

		startButton.setEnabled(false);
		startButton.setText("Loading data…");

		new SwingWorker<BdvStackSource<?>, Void>() {
			@Override
			protected BdvStackSource<?> doInBackground() throws Exception {
				DatasetDefaults.apply(java.util.Collections.singletonList(cfg), false, false);
				return MovieViewer.show(cfg, true);
			}

			@Override
			protected void done() {
				try {
					final BdvStackSource<?> bdv = get();
					ViewTransforms.showFirstKeyPoint(bdv.getBdvHandle().getViewerPanel(), cfg);
					new IntensityFrame(cfg, bdv).setVisible(true);
					setVisible(false);
					dispose();
				} catch (final Exception ex) {
					ex.printStackTrace();
					JOptionPane.showMessageDialog(SetupPanel.this, "Failed to open data:\n" + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
					startButton.setEnabled(true);
					startButton.setText("Start → Intensity");
				}
			}
		}.execute();
	}
}
