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
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;

import org.janelia.flythrough.MovieConfig;
import org.janelia.flythrough.MovieConfig.Segment;
import org.janelia.flythrough.core.ViewTransforms;
import org.janelia.flythrough.core.ViewTransforms.KeyPoint;

import bdv.util.BdvStackSource;
import bdv.viewer.SourceAndConverter;
import bdv.viewer.ViewerPanel;
import org.scijava.ui.behaviour.ClickBehaviour;
import org.scijava.ui.behaviour.io.InputTriggerConfig;
import org.scijava.ui.behaviour.util.Behaviours;

/**
 * Stage 2: navigate the BigDataViewer window and press <b>T</b> to capture the
 * current view as a key point. Key points accumulate, in order, in the side list.
 */
public class NavigatorFrame extends JFrame {

	private static final long serialVersionUID = 1L;

	private final MovieConfig cfg;
	private final BdvStackSource<?> bdv;
	/** Passed on to the verify stage; null = the default single-movie flow (stop there). */
	private final Runnable onVerifyDone;
	/** "Panel 2" in a multi-volume movie, so every stage window says which one it is. */
	private final String panelLabel;
	private final DefaultListModel<String> listModel = new DefaultListModel<>();
	private final JList<String> list = new JList<>(listModel);

	public NavigatorFrame(final MovieConfig cfg, final BdvStackSource<?> bdv) {
		this(cfg, bdv, "Movie Maker", null);
	}

	public NavigatorFrame(final MovieConfig cfg, final BdvStackSource<?> bdv, final String panelLabel, final Runnable onVerifyDone) {
		super(panelLabel + " – Navigate (press T to capture)");
		this.cfg = cfg;
		this.bdv = bdv;
		this.panelLabel = panelLabel;
		this.onVerifyDone = onVerifyDone;
		setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
		buildUi();
		installCaptureBehaviour();
		pack();
		setLocationRelativeTo(null);
	}

	private void buildUi() {
		final JLabel help = new JLabel("<html>Pan / zoom / scroll in the viewer.<br>Press <b>T</b> to capture a key point."
				+ (cfg.displayChannels().size() > 1
						? "<br>Channels toggled off in the viewer (<b>Shift+1</b>, <b>Shift+2</b>, …) stay off at that key point."
						: "")
				+ "</html>");
		help.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

		list.setVisibleRowCount(14);

		final JButton undo = new JButton("Undo last");
		undo.addActionListener(e -> undoLast());
		final JButton done = new JButton("Done → Verify");
		done.addActionListener(e -> onDone());

		final JPanel south = new JPanel();
		south.add(undo);
		south.add(done);

		getContentPane().setLayout(new BorderLayout());
		getContentPane().add(help, BorderLayout.NORTH);
		getContentPane().add(new JScrollPane(list), BorderLayout.CENTER);
		getContentPane().add(south, BorderLayout.SOUTH);

		// reflect any pre-existing key points (e.g. re-entering navigate)
		for (int i = 0; i < cfg.keyPoints.size(); ++i)
			listModel.addElement(describe(i, cfg.keyPoints.get(i)));
	}

	private void installCaptureBehaviour() {
		final ViewerPanel vp = bdv.getBdvHandle().getViewerPanel();
		final Behaviours behaviours = new Behaviours(new InputTriggerConfig());
		behaviours.install(bdv.getBdvHandle().getTriggerbindings(), "movie-maker-capture");
		behaviours.behaviour((ClickBehaviour) (x, y) -> {
			final KeyPoint kp = ViewTransforms.capture(vp);
			// record which channels are on in the viewer, so the key point looks as captured
			final List<MovieConfig.Channel> channels = cfg.displayChannels();
			final List<SourceAndConverter<?>> sources = vp.state().getSources();
			if (channels.size() > 1)
				for (int c = 0; c < channels.size() && c < sources.size(); ++c)
					kp.setHidden(channels.get(c).index, !vp.state().isSourceVisible(sources.get(c)));
			SwingUtilities.invokeLater(() -> {
				cfg.keyPoints.add(kp);
				cfg.segments.add(new Segment(120, 0));
				listModel.addElement(describe(cfg.keyPoints.size() - 1, kp));
				System.out.println("captured " + kp);
			});
		}, "movie-maker-capture", "T");
	}

	private static String describe(final int index, final KeyPoint kp) {
		final double[] c = kp.displayCenter();
		return String.format("%2d:  (%.0f, %.0f, %.0f)  zoom %.5f", index, c[0], c[1], c[2], kp.displayScale());
	}

	private void undoLast() {
		if (cfg.keyPoints.isEmpty())
			return;
		cfg.keyPoints.remove(cfg.keyPoints.size() - 1);
		if (!cfg.segments.isEmpty())
			cfg.segments.remove(cfg.segments.size() - 1);
		listModel.remove(listModel.size() - 1);
	}

	private void onDone() {
		if (cfg.keyPoints.isEmpty()) {
			JOptionPane.showMessageDialog(this, "Capture at least one key point first (press T).", "No key points", JOptionPane.WARNING_MESSAGE);
			return;
		}
		cfg.syncSegments();
		new VerifyFrame(cfg, bdv, panelLabel + " – Verify", onVerifyDone).setVisible(true);
		setVisible(false);
		dispose();
	}
}
