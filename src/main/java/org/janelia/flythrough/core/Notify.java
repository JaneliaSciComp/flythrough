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

import java.awt.GraphicsEnvironment;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.image.BufferedImage;
import java.util.concurrent.TimeUnit;

/**
 * A desktop notification for when a long render ends. Best effort: with no
 * desktop to notify (a cluster node, an SSH session) it does nothing, and it
 * never throws — a failed notification must not turn a finished render into an error.
 */
public final class Notify {

	private Notify() {}

	public static void send(final String title, final String message) {
		System.out.println(title + ": " + message);
		try {
			final String os = System.getProperty("os.name", "").toLowerCase();
			// title and message go in as arguments, not spliced into the script, so no quoting to get wrong
			if (os.contains("mac") && run("osascript",
					"-e", "on run argv",
					"-e", "display notification (item 2 of argv) with title (item 1 of argv)",
					"-e", "end run",
					title, message))
				return;
			if (os.contains("linux") && run("notify-send", title, message))
				return;
			tray(title, message);
		} catch (final Throwable t) {
			// best effort
		}
	}

	/** "2 h 14 min", "3 min 5 s", "12 s" since {@code startMillis}. */
	public static String elapsed(final long startMillis) {
		final long s = Math.max(0, (System.currentTimeMillis() - startMillis) / 1000);
		if (s >= 3600)
			return (s / 3600) + " h " + (s % 3600 / 60) + " min";
		if (s >= 60)
			return (s / 60) + " min " + (s % 60) + " s";
		return s + " s";
	}

	/** Run a notifier command; true if it ran and exited cleanly. */
	private static boolean run(final String... cmd) {
		try {
			final Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
			// wait briefly: the headless renders System.exit right after this
			return p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0;
		} catch (final Exception e) {
			return false;
		}
	}

	private static void tray(final String title, final String message) throws Exception {
		if (GraphicsEnvironment.isHeadless())
			return;
		Toolkit.getDefaultToolkit().beep();
		if (!SystemTray.isSupported())
			return;
		final TrayIcon icon = new TrayIcon(new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB), "Flythrough");
		SystemTray.getSystemTray().add(icon);
		icon.displayMessage(title, message, TrayIcon.MessageType.INFO);
		// ponytail: icon removed after a fixed 10 s, the message may outlive it on some desktops
		final Thread t = new Thread(() -> {
			try {
				Thread.sleep(10_000);
			} catch (final InterruptedException e) {
				// fall through
			}
			SystemTray.getSystemTray().remove(icon);
		});
		t.setDaemon(true);
		t.start();
	}
}
