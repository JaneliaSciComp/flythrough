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
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;

import org.janelia.flythrough.Flythrough;
import org.janelia.flythrough.MovieConfig;
import org.janelia.flythrough.core.DatasetDefaults;
import org.janelia.flythrough.core.MovieViewer;
import org.janelia.flythrough.core.MultiMovie;
import org.janelia.flythrough.core.ViewTransforms;

import bdv.util.BdvStackSource;

/**
 * Multi-volume authoring, from scratch.
 *
 * <p>Runs the ordinary single-movie stages, but reordered so that the panels can
 * be made to match before any of them is committed to:</p>
 *
 * <ol>
 *   <li><b>Panels</b> — one dataset form per volume, either new or loaded from
 *       saved configs with <b>Load configs…</b>, each with its own canvas
 *       size, plus the output directory, FPS and the rows &times; columns grid,
 *       which are common to all. Each panel renders into its own {@code panel-N}
 *       subfolder of the shared directory, and the tiled movie into
 *       {@code combined}.</li>
 *   <li><b>Intensity</b> — every panel opens at once, each with its own intensity
 *       window, so normalization / CLAHE / clipping can be tuned against each
 *       other. <b>Compare side by side</b> tiles the live viewers.</li>
 *   <li><b>Key points</b> — once the look is settled, walk the panels one at a
 *       time through navigate and verify, each a plain single-movie stage.</li>
 *   <li><b>Combine</b> — hands the saved configs to {@link MultiFrame}.</li>
 * </ol>
 */
public class MultiAuthorFrame extends JFrame {

	private static final long serialVersionUID = 1L;

	private static final int PREVIEW_MAX_WIDTH = 1400;

	private final JTabbedPane tabs = new JTabbedPane();
	private final List<SetupPanel.DatasetForm> forms = new ArrayList<>();
	/**
	 * Parallel to {@link #forms}: the saved config a tab is editing, or null for a
	 * new panel. An edited panel keeps its own output directory, key points and
	 * timing instead of being treated as a fresh {@code panel-N}.
	 */
	private final List<MovieConfig> loaded = new ArrayList<>();

	private final JTextField moviePath = new JTextField(40);
	private final JTextField fps = new JTextField("60", 8);
	private final JCheckBox fixWidth = new JCheckBox("width");
	private final JCheckBox fixHeight = new JCheckBox("height");
	private final JTextField rows = new JTextField("", 3);
	private final JTextField cols = new JTextField("", 3);
	private final JLabel gridLabel = new JLabel();

	private final JTextField loadPattern = new JTextField(26);
	private final JButton loadPanels = new JButton("Load");
	private final JButton addPanel = new JButton("Add panel");
	private final JButton removePanel = new JButton("Remove panel");
	private final JButton startButton = new JButton("Open all → Intensity");
	private final JButton compareButton = new JButton("Compare layout");
	private final JButton keyPointsButton = new JButton("Done → Key points");

	private final JLabel status = new JLabel(" ");
	private final JLabel preview = new JLabel("fill in the panels, press Open all → Intensity, then Compare layout", JLabel.CENTER);

	private final List<MovieConfig> cfgs = new ArrayList<>();
	private final List<BdvStackSource<?>> viewers = new ArrayList<>();
	/** One per panel, in the tabs, each owning that panel's live viewer. */
	private final List<IntensityFrame.IntensityForm> intensityForms = new ArrayList<>();
	private final List<File> savedConfigs = new ArrayList<>();

	/** Which panel is capturing key points. */
	private int currentPanel = 0;

	public MultiAuthorFrame() {
		this(java.util.Collections.emptyList());
	}

	/** @param configFiles saved panels to edit, or empty to start a new movie */
	public MultiAuthorFrame(final List<File> configFiles) {
		super("Movie Maker – Multi-volume setup");
		setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
		buildUi();
		if (configFiles.isEmpty()) {
			addPanelTab();
			addPanelTab();
		} else {
			loadConfigs(configFiles);
		}
		pack();
		setLocationRelativeTo(null);
	}

	private void buildUi() {
		final JPanel canvas = new JPanel(new GridBagLayout());
		final GridBagConstraints c = new GridBagConstraints();
		c.insets = new Insets(3, 5, 3, 5);
		c.anchor = GridBagConstraints.WEST;
		final String gridTip = "Panels fill the grid in reading order: left to right, then down. Spare cells at the end stay empty.";
		rows.setToolTipText(gridTip);
		cols.setToolTipText(gridTip);
		SetupPanel.onEdit(rows, this::updateGridLabel);
		SetupPanel.onEdit(cols, this::updateGridLabel);
		final JPanel grid = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
		grid.add(rows);
		grid.add(new JLabel("×"));
		grid.add(cols);
		grid.add(gridLabel);

		moviePath.setToolTipText("<html>Each panel renders into its own <tt>panel-N</tt> subfolder,<br>"
				+ "and the tiled movie into <tt>combined</tt>.</html>");
		int row = 0;
		row = SetupPanel.addRow(canvas, c, row, "Movie output directory:", SetupPanel.browseField(moviePath, false));
		row = SetupPanel.addRow(canvas, c, row, "FPS (for playback):", fps);
		row = SetupPanel.addRow(canvas, c, row, "Grid (rows × columns):", grid);

		final JPanel fixed = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
		fixed.add(fixWidth);
		fixed.add(fixHeight);
		fixed.setToolTipText("<html>Applies to panels whose screen size is left blank.<br>"
				+ "<b>Neither</b>: each panel sized from its own X:Y aspect.<br>"
				+ "<b>height</b>: one shared height, widths follow each aspect.<br>"
				+ "<b>width</b>: one shared width, heights follow.<br>"
				+ "<b>Both</b>: one shared canvas, averaged.</html>");
		row = SetupPanel.addRow(canvas, c, row, "Auto size — match:", fixed);
		canvas.setBorder(BorderFactory.createTitledBorder("Shared by every panel (sizes are per panel)"));

		// selecting a tab raises that panel's viewer, so the tabs double as a way to
		// pick one out of a stack of otherwise identical viewer windows
		tabs.addChangeListener(e -> raisePanel(tabs.getSelectedIndex(), false));

		final String loadTip = "<html>Edit an existing multi-volume movie.<br>"
				+ "Drop its panels' <tt>movie-config.json</tt> files here, or type a glob:<br>"
				+ "<tt>~/movies/big/panel-*/movie-config.json</tt></html>";
		loadPattern.setToolTipText(loadTip);
		loadPanels.setToolTipText(loadTip);
		SetupPanel.installFilesDrop(loadPattern, this::loadConfigs);
		loadPattern.addActionListener(e -> onLoadPattern());
		loadPanels.addActionListener(e -> onLoadPattern());
		addPanel.addActionListener(e -> addPanelTab());
		removePanel.addActionListener(e -> removePanelTab());
		startButton.addActionListener(e -> onStart());
		compareButton.addActionListener(e -> onCompare());
		compareButton.setEnabled(false);
		compareButton.setToolTipText("Available once the viewers are open: tiles what they are showing right now, to judge the intensity match and the layout");
		keyPointsButton.addActionListener(e -> startKeyPoints());
		keyPointsButton.setEnabled(false);

		final JPanel tabButtons = new JPanel(new FlowLayout(FlowLayout.LEFT));
		tabButtons.add(addPanel);
		tabButtons.add(removePanel);
		tabButtons.add(new JLabel("   Load saved:"));
		tabButtons.add(loadPattern);
		tabButtons.add(loadPanels);

		final JPanel top = new JPanel(new BorderLayout());
		top.add(tabs, BorderLayout.CENTER);
		top.add(tabButtons, BorderLayout.SOUTH);

		preview.setOpaque(true);
		preview.setBackground(Color.DARK_GRAY);
		preview.setForeground(Color.LIGHT_GRAY);
		final JScrollPane previewScroll = new JScrollPane(preview);
		previewScroll.setPreferredSize(new Dimension(880, 260));
		previewScroll.setBorder(BorderFactory.createTitledBorder("Comparison"));

		final JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
		actions.add(startButton);
		actions.add(compareButton);
		actions.add(keyPointsButton);
		status.setBorder(BorderFactory.createEmptyBorder(2, 8, 6, 8));

		final JPanel south = new JPanel();
		south.setLayout(new BoxLayout(south, BoxLayout.Y_AXIS));
		south.add(actions);
		south.add(status);

		final JPanel centre = new JPanel(new BorderLayout());
		centre.add(canvas, BorderLayout.NORTH);
		centre.add(previewScroll, BorderLayout.CENTER);

		getContentPane().setLayout(new BorderLayout());
		getContentPane().add(top, BorderLayout.NORTH);
		getContentPane().add(centre, BorderLayout.CENTER);
		getContentPane().add(south, BorderLayout.SOUTH);
	}

	// ---- stage 1: panels ----

	private void addPanelTab() {
		final SetupPanel.DatasetForm form = new SetupPanel.DatasetForm(false);
		forms.add(form);
		loaded.add(null);
		tabs.addTab("Panel " + forms.size(), form);
		tabs.setSelectedIndex(forms.size() - 1);
		removePanel.setEnabled(forms.size() > 1);
		updateGridLabel();
	}

	private void removePanelTab() {
		final int i = tabs.getSelectedIndex();
		if (i < 0 || forms.size() <= 1)
			return;
		forms.remove(i);
		loaded.remove(i);
		tabs.remove(i);
		for (int k = 0; k < forms.size(); ++k)
			tabs.setTitleAt(k, "Panel " + (k + 1));
		removePanel.setEnabled(forms.size() > 1);
		updateGridLabel();
	}

	private void onLoadPattern() {
		try {
			loadConfigs(MovieConfig.matching(loadPattern.getText()));
		} catch (final Exception ex) {
			ex.printStackTrace();
			JOptionPane.showMessageDialog(this, "Could not expand that path:\n" + ex.getMessage(),
					"Error", JOptionPane.ERROR_MESSAGE);
		}
	}

	/** Replace the panels with the ones in a set of saved configs, for editing. */
	private void loadConfigs(final List<File> files) {
		if (files == null || files.isEmpty()) {
			JOptionPane.showMessageDialog(this, "No config files matched.", "Nothing to load", JOptionPane.WARNING_MESSAGE);
			return;
		}

		final List<MovieConfig> picked = new ArrayList<>();
		for (final File f : files) {
			try {
				picked.add(MovieConfig.load(f));
			} catch (final Exception ex) {
				ex.printStackTrace();
				JOptionPane.showMessageDialog(this, "Failed to load " + f + ":\n" + ex.getMessage(),
						"Error", JOptionPane.ERROR_MESSAGE);
			}
		}
		if (picked.isEmpty())
			return;

		forms.clear();
		loaded.clear();
		tabs.removeAll();
		for (final MovieConfig cfg : picked) {
			final SetupPanel.DatasetForm form = new SetupPanel.DatasetForm(false);
			form.loadFrom(cfg);
			forms.add(form);
			loaded.add(cfg);
			tabs.addTab("Panel " + forms.size(), form);
		}
		removePanel.setEnabled(forms.size() > 1);
		tabs.setSelectedIndex(0);

		// the loaded panels keep their own output directories; the shared field only
		// has to cover "combined" and any panel added from here on
		final File root = commonParent(picked);
		if (root != null && moviePath.getText().trim().isEmpty())
			moviePath.setText(root.getAbsolutePath());
		fps.setText(Integer.toString(picked.get(0).fps));
		updateGridLabel();
		status.setText("Editing " + picked.size() + " saved panel(s).");
	}

	/** The one directory all the panels sit in, or null if they are scattered. */
	private static File commonParent(final List<MovieConfig> cfgs) {
		File common = null;
		for (final MovieConfig c : cfgs) {
			if (c.moviePath == null || c.moviePath.trim().isEmpty())
				return null;
			final File p = new File(c.moviePath).getAbsoluteFile().getParentFile();
			if (p == null)
				return null;
			if (common == null)
				common = p;
			else if (!common.equals(p))
				return null;
		}
		return common;
	}

	/**
	 * The validated column count for the current fields, or 0 after telling the
	 * user what is wrong with them.
	 */
	private int columns() {
		try {
			return MultiMovie.checkGrid(gridRows(), gridCols(), forms.size());
		} catch (final NumberFormatException ex) {
			JOptionPane.showMessageDialog(this, "Set the grid rows and columns first.",
					"Layout not set", JOptionPane.WARNING_MESSAGE);
		} catch (final IllegalArgumentException ex) {
			JOptionPane.showMessageDialog(this, ex.getMessage(), "Layout too small", JOptionPane.ERROR_MESSAGE);
		}
		return 0;
	}

	private int gridRows() {
		return Integer.parseInt(rows.getText().trim());
	}

	private int gridCols() {
		return Integer.parseInt(cols.getText().trim());
	}

	private void updateGridLabel() {
		gridLabel.setText(gridSummary(rows.getText(), cols.getText(), forms.size()));
	}

	/** "= 6 cells for 5 panels", or what is still missing. Shared with {@link MultiFrame}. */
	static String gridSummary(final String rowsText, final String colsText, final int panels) {
		final int cells;
		try {
			cells = Integer.parseInt(rowsText.trim()) * Integer.parseInt(colsText.trim());
		} catch (final NumberFormatException ex) {
			return "  (set rows and columns)";
		}
		return cells < panels
				? "  = " + cells + " cells — too few for " + panels + " panels"
				: "  = " + cells + " cells for " + panels + " panels";
	}

	/** Where panel {@code i} renders its frames, under the shared output directory. */
	private File panelDir(final int i) {
		return new File(moviePath.getText().trim(), "panel-" + (i + 1));
	}

	/** Where the tiled movie goes, under the shared output directory. */
	private File combinedDir() {
		return new File(moviePath.getText().trim(), "combined");
	}

	private void onStart() {
		cfgs.clear();
		if (columns() == 0)
			return;
		if (moviePath.getText().trim().isEmpty()) {
			JOptionPane.showMessageDialog(this, "Please fill in the movie output directory.", "Missing input", JOptionPane.ERROR_MESSAGE);
			return;
		}
		try {
			for (int i = 0; i < forms.size(); ++i) {
				final String missing = forms.get(i).missingPaths();
				if (missing != null) {
					JOptionPane.showMessageDialog(this, "Panel " + (i + 1) + " is missing the " + missing + ".",
							"Missing input", JOptionPane.ERROR_MESSAGE);
					tabs.setSelectedIndex(i);
					return;
				}
				// an edited panel keeps its own config — and so its key points, timing
				// and output directory — and only takes the dataset fields from the form
				final MovieConfig cfg = loaded.get(i) != null ? loaded.get(i) : new MovieConfig();
				forms.get(i).readInto(cfg);
				if (cfg.moviePath == null || cfg.moviePath.trim().isEmpty())
					cfg.moviePath = panelDir(i).getAbsolutePath();
				cfg.fps = Integer.parseInt(fps.getText().trim());
				// as in the single-movie setup: turn captured views with the orientation
				cfg.applyOrientationToKeyPoints();
				cfgs.add(cfg);
			}
		} catch (final NumberFormatException ex) {
			JOptionPane.showMessageDialog(this, "Please check numeric fields: " + ex.getMessage(), "Invalid input", JOptionPane.ERROR_MESSAGE);
			cfgs.clear();
			return;
		}

		final String clash = Flythrough.duplicateMoviePath(cfgs);
		if (clash != null) {
			JOptionPane.showMessageDialog(this,
					"Two panels share the movie directory\n" + clash + "\nand would overwrite each other's frames.",
					"Conflicting output", JOptionPane.ERROR_MESSAGE);
			cfgs.clear();
			return;
		}

		setPanelsEditable(false);
		startButton.setText("Loading data…");
		status.setText("Reading dataset defaults…");

		new SwingWorker<List<BdvStackSource<?>>, Integer>() {
			@Override
			protected List<BdvStackSource<?>> doInBackground() throws Exception {
				// canvas size and clip range come from the data; for several panels the
				// auto canvas is shared, so the grid comes out regular
				DatasetDefaults.apply(cfgs, fixWidth.isSelected(), fixHeight.isSelected());

				// one dataset at a time, so a slow panel does not look like a hang
				final List<BdvStackSource<?>> vs = new ArrayList<>();
				for (final MovieConfig cfg : cfgs) {
					publish(vs.size() + 1);
					vs.add(MovieViewer.show(cfg, true));
				}
				return vs;
			}

			@Override
			protected void process(final List<Integer> chunks) {
				status.setText("Opening viewer " + chunks.get(chunks.size() - 1) + " of " + cfgs.size() + "…");
			}

			@Override
			protected void done() {
				startButton.setText("Open all → Intensity");
				try {
					viewers.addAll(get());
					for (int i = 0; i < viewers.size(); ++i)
						ViewTransforms.showFirstKeyPoint(
								viewers.get(i).getBdvHandle().getViewerPanel(), cfgs.get(i));
					openIntensityTabs();
				} catch (final Exception ex) {
					ex.printStackTrace();
					JOptionPane.showMessageDialog(MultiAuthorFrame.this, "Failed to open data:\n" + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
					closeViewers();
					setPanelsEditable(true);
					status.setText(" ");
				}
			}
		}.execute();
	}

	private void setPanelsEditable(final boolean editable) {
		startButton.setEnabled(editable);
		addPanel.setEnabled(editable);
		loadPanels.setEnabled(editable);
		loadPattern.setEnabled(editable);
		removePanel.setEnabled(editable && forms.size() > 1);
		for (final SetupPanel.DatasetForm f : forms)
			f.setEnabled(editable);
		moviePath.setEnabled(editable);
		fps.setEnabled(editable);
		rows.setEnabled(editable);
		cols.setEnabled(editable);
		fixWidth.setEnabled(editable);
		fixHeight.setEnabled(editable);
	}

	// ---- stage 2: intensity, all panels at once ----

	private void openIntensityTabs() {
		compareButton.setEnabled(true);
		keyPointsButton.setEnabled(true);

		// the dataset settings are locked in now, so reuse the tabs for the controls
		// that still matter: every panel stays tunable in this one window
		intensityForms.clear();
		for (int i = 0; i < cfgs.size(); ++i) {
			final IntensityFrame.IntensityForm form =
					new IntensityFrame.IntensityForm(cfgs.get(i), viewers.get(i), panelWindowTitle(i));
			intensityForms.add(form);
			tabs.setComponentAt(i, form);
		}
		tabs.setSelectedIndex(0);
		titleViewers();
		status.setText("Tune each panel's tab, press Reload preview to see it, and Compare layout to check the match.");
	}

	private void onCompare() {
		if (viewers.isEmpty())
			return;
		final int columns = columns();
		if (columns == 0)
			return;

		// apply any typed-but-unapplied sizes, so the comparison shows the layout
		// the movie would actually have
		for (final IntensityFrame.IntensityForm f : intensityForms)
			if (!f.commitSize())
				return;

		// "Reload preview" swaps a tab's viewer for a fresh one and closes the old,
		// so re-read them here instead of trusting what we cached when they opened —
		// otherwise this tiles closed, blank viewers.
		syncViewers();

		final List<BufferedImage> shots = new ArrayList<>();
		for (final BdvStackSource<?> v : viewers)
			shots.add(MultiMovie.snapshot(v.getBdvHandle().getViewerPanel()));
		preview.setText(null);
		preview.setIcon(new ImageIcon(MultiMovie.fit(MultiMovie.tile(shots, columns), PREVIEW_MAX_WIDTH)));
	}

	/** Pick up any viewer an intensity tab has rebuilt since we last looked. */
	private void syncViewers() {
		for (int i = 0; i < intensityForms.size() && i < viewers.size(); ++i)
			viewers.set(i, intensityForms.get(i).viewer());
		titleViewers();
	}

	private String panelWindowTitle(final int i) {
		return "Panel " + (i + 1) + " — " + new File(cfgs.get(i).dataPath).getName();
	}

	/**
	 * Name each viewer window after its panel. The intensity tabs re-apply this
	 * themselves after a reload; this covers the initial open and anything that
	 * replaced a viewer outside them.
	 */
	private void titleViewers() {
		for (int i = 0; i < cfgs.size(); ++i) {
			final BdvStackSource<?> v = liveViewer(i);
			if (v != null)
				MovieViewer.setWindowTitle(v, panelWindowTitle(i));
		}
	}

	private static Window windowOf(final BdvStackSource<?> v) {
		return SwingUtilities.getWindowAncestor(v.getBdvHandle().getViewerPanel());
	}

	/**
	 * The viewer panel {@code i} is showing right now, preferring the intensity
	 * tab's, which is the one a reload replaces. Null before the viewers open.
	 */
	private BdvStackSource<?> liveViewer(final int i) {
		if (i < 0)
			return null;
		if (i < intensityForms.size())
			return intensityForms.get(i).viewer();
		return i < viewers.size() ? viewers.get(i) : null;
	}

	/**
	 * Bring panel {@code i}'s viewer window to the front.
	 *
	 * @param focus also give it keyboard focus. False when the user merely selected
	 *        a tab — stealing focus there would send their next keystroke to the
	 *        viewer instead of the form they are about to edit.
	 */
	private void raisePanel(final int i, final boolean focus) {
		final BdvStackSource<?> v = liveViewer(i);
		if (v == null)
			return;
		final Window w = windowOf(v);
		if (w == null)
			return;
		w.setVisible(true);
		w.toFront();
		if (focus)
			w.requestFocus();
		else
			requestFocus();
	}

	// ---- stage 3: key points, one panel at a time ----

	private void startKeyPoints() {
		// a tab edited but never previewed would otherwise capture key points against
		// intensities the rendered movie will not use
		for (int i = 0; i < intensityForms.size(); ++i) {
			if (intensityForms.get(i).isReloading())
				return;
			if (!intensityForms.get(i).commitSize()) {
				tabs.setSelectedIndex(i);
				return;
			}
			if (intensityForms.get(i).needsReload()) {
				tabs.setSelectedIndex(i);
				JOptionPane.showMessageDialog(this,
						"Panel " + (i + 1) + " has changed since its last preview – reloading.\n"
								+ "Press Done again once every panel looks right.",
						"Not previewed yet", JOptionPane.INFORMATION_MESSAGE);
				intensityForms.get(i).reload(null);
				return;
			}
		}
		syncViewers();
		keyPointsButton.setEnabled(false);
		currentPanel = 0;
		savedConfigs.clear();
		nextPanel();
	}

	private void nextPanel() {
		if (currentPanel >= cfgs.size()) {
			finish();
			return;
		}
		final int i = currentPanel;
		status.setText("Panel " + (i + 1) + " of " + cfgs.size() + ": capture key points with T, then set the timing.");
		tabs.setSelectedIndex(i);

		// with every panel's viewer on screen at once, raise the one being captured
		// and focus it, so T goes where the user expects
		raisePanel(i, true);

		new NavigatorFrame(cfgs.get(i), viewers.get(i),
				"Panel " + (i + 1) + " of " + cfgs.size(),
				() -> {
					savedConfigs.add(cfgs.get(i).configFile());
					++currentPanel;
					nextPanel();
				}).setVisible(true);
	}

	private void finish() {
		closeViewers();
		new MultiFrame(savedConfigs, gridRows(), gridCols(), combinedDir()).setVisible(true);
		setVisible(false);
		dispose();
	}

	private void closeViewers() {
		final List<BdvStackSource<?>> old = new ArrayList<>(viewers);
		viewers.clear();
		SwingUtilities.invokeLater(() -> {
			for (final BdvStackSource<?> v : old) {
				final Window w = SwingUtilities.getWindowAncestor(v.getBdvHandle().getViewerPanel());
				v.getBdvHandle().close();
				if (w != null)
					w.dispose();
			}
		});
	}
}
