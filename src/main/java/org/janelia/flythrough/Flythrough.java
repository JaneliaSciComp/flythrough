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
package org.janelia.flythrough;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;

import javax.swing.SwingUtilities;

import org.janelia.flythrough.MovieConfig.Timeline;
import org.janelia.flythrough.core.MovieRenderer;
import org.janelia.flythrough.core.MovieViewer;
import org.janelia.flythrough.core.MultiMovie;
import org.janelia.flythrough.core.Notify;
import org.janelia.flythrough.gui.SetupPanel;

import bdv.util.BdvStackSource;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * Entry point.
 *
 * <ul>
 *   <li>No arguments: launch the authoring GUI (setup &rarr; navigate &rarr; verify).</li>
 *   <li>{@code --config <file>}: headless render of a saved config to a PNG sequence.</li>
 *   <li>{@code --multi <file>...}: headless render of several configs, tiled into
 *       a grid as one PNG sequence.</li>
 * </ul>
 */
@Command(name = "flythrough", mixinStandardHelpOptions = true,
		description = "Author and render fly-through movies of 3D microscopy volumes (N5 / OME-Zarr).")
public class Flythrough implements Callable<Void> {

	@Option(names = "--config", description = "Render this movie config JSON headlessly (no GUI).")
	private File config;

	@Option(names = "--multi", arity = "1..*", paramLabel = "<config>",
			description = "Render these movie configs and tile them side by side into one PNG sequence (no GUI).")
	private List<File> multi;

	@Option(names = "--out", paramLabel = "<dir>",
			description = "Output directory for --multi (default: a \"multi\" folder beside the first config's movie directory).")
	private File out;

	@Option(names = "--rows", paramLabel = "<n>",
			description = "Grid rows for --multi. Required with --multi.")
	private int rows = 0;

	@Option(names = "--columns", paramLabel = "<n>",
			description = "Grid columns for --multi; panels fill it in reading order. Required with --multi.")
	private int columns = 0;

	public static void main(final String... args) {
		new CommandLine(new Flythrough()).execute(args);
	}

	@Override
	public Void call() throws Exception {
		final long start = System.currentTimeMillis();
		// load Notify now: it is otherwise first needed when the render ends, and if
		// the jar was rebuilt meanwhile the running JVM can no longer load it
		Notify.elapsed(start);
		try {
			if (multi != null && !multi.isEmpty()) {
				renderMultiHeadless(multi, out, rows, columns);
				return null;
			}
			if (config != null) {
				renderHeadless(config);
				return null;
			}
		} catch (final Exception e) {
			Notify.send("Render failed", e.getMessage() + " (after " + Notify.elapsed(start) + ")");
			throw e;
		}
		SwingUtilities.invokeLater(() -> new SetupPanel().setVisible(true));
		return null;
	}

	/** Load a config and render its PNG sequence, then exit. */
	public static void renderHeadless(final File configFile) throws Exception {

		final MovieConfig cfg = MovieConfig.load(configFile);
		System.out.println("Loaded config: " + cfg.keyPoints.size() + " key point(s)");
		final long start = System.currentTimeMillis();
		render(cfg);
		Notify.send("Render done", "Rendered " + cfg.moviePath + " in " + Notify.elapsed(start));
		System.exit(0);
	}

	/**
	 * Load several configs, render each one, and tile the results into one PNG
	 * sequence, then exit.
	 */
	public static void renderMultiHeadless(final List<File> configFiles, File outDir,
			final int rows, final int columns) throws Exception {

		// fail on the layout before spending hours rendering panels for it
		if (rows < 1 || columns < 1)
			throw new IllegalArgumentException("--multi needs --rows and --columns");

		final List<MovieConfig> cfgs = new ArrayList<>();
		for (final File f : configFiles)
			cfgs.add(MovieConfig.load(f));
		MultiMovie.checkGrid(rows, columns, cfgs.size());

		final String clash = duplicateMoviePath(cfgs);
		if (clash != null)
			throw new IllegalArgumentException("two configs share the movie directory " + clash
					+ " and would overwrite each other's frames");

		if (outDir == null) {
			final File first = new File(cfgs.get(0).moviePath).getAbsoluteFile();
			outDir = new File(first.getParentFile() == null ? first : first.getParentFile(), "multi");
		}

		final long start = System.currentTimeMillis();
		for (final MovieConfig cfg : cfgs) {
			System.out.println("Panel: " + cfg.dataPath);
			render(cfg);
		}
		final File images = new File(outDir, "images");
		MovieRenderer.encode(images, cfgs.get(0).fps, MultiMovie.compose(imageDirs(cfgs), images, columns));
		Notify.send("Render done", cfgs.size() + " panels tiled into " + outDir + " in " + Notify.elapsed(start));
		System.exit(0);
	}

	/** The {@code images/} folder each config renders its frames into. */
	public static List<File> imageDirs(final List<MovieConfig> cfgs) {
		final List<File> dirs = new ArrayList<>();
		for (final MovieConfig c : cfgs)
			dirs.add(new File(c.moviePath, "images"));
		return dirs;
	}

	/**
	 * The first movie directory used by more than one config, or null. Two panels
	 * rendering into the same folder would silently overwrite each other's frames.
	 */
	public static String duplicateMoviePath(final List<MovieConfig> cfgs) {
		final Set<String> seen = new HashSet<>();
		for (final MovieConfig c : cfgs) {
			final String p = new File(c.moviePath).getAbsolutePath();
			if (!seen.add(p))
				return p;
		}
		return null;
	}

	/**
	 * Render a config to a PNG sequence using a fresh non-volatile viewer (so
	 * frames are fully resolved). Does not exit the JVM, so the GUI can call it.
	 */
	public static void render(final MovieConfig cfg) throws Exception {

		final BdvStackSource<?> bdv = MovieViewer.show(cfg, false);
		try {
			// give the viewer a moment to initialise before offscreen rendering
			Thread.sleep(3000);

			final Timeline tl = cfg.buildTimeline();
			System.out.println("Rendering " + tl.totalFrames() + " frames to " + cfg.moviePath);

			MovieRenderer.recordMovie(bdv.getBdvHandle().getViewerPanel(), cfg, tl);
			MovieRenderer.encode(new File(cfg.moviePath, "images"), cfg.fps, tl.totalFrames());
		} finally {
			// multi-volume renders call this once per panel: don't leak a viewer each time
			SwingUtilities.invokeLater(() -> bdv.getBdvHandle().close());
		}
	}
}
