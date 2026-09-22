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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.janelia.saalfeldlab.n5.N5Reader;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import mpicbg.spim.data.sequence.FinalVoxelDimensions;

import mpicbg.spim.data.sequence.VoxelDimensions;

/**
 * Reads per-scale-level physical spacing (and hence anisotropy and pyramid
 * downsampling) from a dataset's OME-NGFF {@code multiscales} metadata, so that
 * neither an anisotropy constant nor a hand-written {@code computeScales} lambda
 * is needed.
 *
 * <p>Spacing arrays are returned in imglib2 axis order (x, y, z) — i.e. the
 * reverse of the stored/NGFF order (…, z, y, x) — to match what
 * {@code N5Utils.open} presents after trailing singleton (c, t) dimensions are
 * stripped.</p>
 */
public final class ZarrScaleMetadata {

	/** Per-level physical spacing in imglib2 order {x, y, z}; index = scale level. */
	public final double[][] levelSpacingXYZ;

	/** Physical unit reported by the metadata (e.g. "micrometer"); may be "px" for the fallback. */
	public final String unit;

	/** True when the numbers came from real metadata rather than the isotropic fallback. */
	public final boolean fromMetadata;

	private ZarrScaleMetadata(final double[][] levelSpacingXYZ, final String unit, final boolean fromMetadata) {
		this.levelSpacingXYZ = levelSpacingXYZ;
		this.unit = unit;
		this.fromMetadata = fromMetadata;
	}

	/**
	 * Read the multiscale metadata for {@code group} and produce at least
	 * {@code numLevels} spacing entries. On any failure (missing / unparseable
	 * metadata) an isotropic, factor-2-per-level fallback is returned.
	 */
	public static ZarrScaleMetadata read(final N5Reader n5, final String group, final int numLevels) {

		try {
			final JsonElement multiscales = findMultiscales(n5, group);
			if (multiscales != null && multiscales.isJsonArray() && multiscales.getAsJsonArray().size() > 0) {
				final JsonObject ms = multiscales.getAsJsonArray().get(0).getAsJsonObject();
				final double[][] spacing = parseSpacing(ms);
				if (spacing != null && spacing.length > 0) {
					final String u = parseUnit(ms);
					return new ZarrScaleMetadata(spacing, u, true);
				}
			}
		} catch (final Exception e) {
			System.out.println("ZarrScaleMetadata: could not parse OME-NGFF multiscales (" + e + "); using isotropic fallback.");
		}

		System.out.println("ZarrScaleMetadata: no usable multiscales metadata; assuming isotropic spacing with factor-2 downsampling per level.");
		final double[][] spacing = new double[Math.max(1, numLevels)][3];
		for (int l = 0; l < spacing.length; ++l) {
			final double f = 1 << l;
			spacing[l] = new double[]{f, f, f};
		}
		return new ZarrScaleMetadata(spacing, "px", false);
	}

	private static JsonElement findMultiscales(final N5Reader n5, final String group) {

		final String g = (group == null || group.isEmpty()) ? "/" : group;

		JsonElement ms = getAttribute(n5, g, "multiscales");
		if (ms != null && ms.isJsonArray())
			return ms;

		// OME-Zarr v3 (OME 0.5) nests everything under an "ome" object
		final JsonElement ome = getAttribute(n5, g, "ome");
		if (ome != null && ome.isJsonObject()) {
			final JsonElement nested = ome.getAsJsonObject().get("multiscales");
			if (nested != null && nested.isJsonArray())
				return nested;
		}
		return null;
	}

	private static JsonElement getAttribute(final N5Reader n5, final String group, final String key) {
		try {
			return n5.getAttribute(group, key, JsonElement.class);
		} catch (final Exception e) {
			return null;
		}
	}

	/**
	 * @return per-level spacing in imglib2 (x,y,z) order, or null if unparseable.
	 */
	private static double[][] parseSpacing(final JsonObject ms) {

		final JsonArray datasets = ms.getAsJsonArray("datasets");
		if (datasets == null || datasets.size() == 0)
			return null;

		// spatial axis indices (in NGFF order); default to the last 3 if no axes block
		final int[] spatialAxes = spatialAxisIndices(ms, firstScaleLength(datasets));

		// optional multiscale-level scale transform, applied to every level
		final double[] globalScale = firstScaleTransform(ms.getAsJsonArray("coordinateTransformations"));

		final List<double[]> out = new ArrayList<>();
		for (int i = 0; i < datasets.size(); ++i) {
			final JsonObject ds = datasets.get(i).getAsJsonObject();
			final double[] scale = firstScaleTransform(ds.getAsJsonArray("coordinateTransformations"));
			if (scale == null)
				return null;

			if (globalScale != null)
				for (int a = 0; a < scale.length && a < globalScale.length; ++a)
					scale[a] *= globalScale[a];

			// pick spatial axes in NGFF order (…, z, y, x) then reverse to (x, y, z)
			final double[] spatialNgff = new double[spatialAxes.length];
			for (int s = 0; s < spatialAxes.length; ++s)
				spatialNgff[s] = scale[spatialAxes[s]];

			final double[] xyz = new double[3];
			final int n = spatialNgff.length;
			// map the last 3 spatial axes (z,y,x) -> (x,y,z)
			xyz[0] = spatialNgff[n - 1];
			xyz[1] = spatialNgff[n - 2];
			xyz[2] = spatialNgff[n - 3];
			out.add(xyz);
		}
		return out.toArray(new double[0][]);
	}

	private static int firstScaleLength(final JsonArray datasets) {
		final double[] s = firstScaleTransform(datasets.get(0).getAsJsonObject().getAsJsonArray("coordinateTransformations"));
		return s == null ? 3 : s.length;
	}

	/** Extract the {@code scale} array from a coordinateTransformations list. */
	private static double[] firstScaleTransform(final JsonArray transforms) {
		if (transforms == null)
			return null;
		for (int i = 0; i < transforms.size(); ++i) {
			final JsonObject t = transforms.get(i).getAsJsonObject();
			if (t.has("type") && "scale".equals(t.get("type").getAsString()) && t.has("scale")) {
				final JsonArray a = t.getAsJsonArray("scale");
				final double[] s = new double[a.size()];
				for (int k = 0; k < s.length; ++k)
					s[k] = a.get(k).getAsDouble();
				return s;
			}
		}
		return null;
	}

	/** Indices of spatial ("space") axes in NGFF order, or the last 3 if no axes block. */
	private static int[] spatialAxisIndices(final JsonObject ms, final int numAxes) {
		final JsonArray axes = ms.getAsJsonArray("axes");
		if (axes != null && axes.size() > 0) {
			final List<Integer> spatial = new ArrayList<>();
			for (int i = 0; i < axes.size(); ++i) {
				final JsonObject ax = axes.get(i).getAsJsonObject();
				final String type = ax.has("type") ? ax.get("type").getAsString() : "space";
				if ("space".equals(type))
					spatial.add(i);
			}
			if (spatial.size() >= 3) {
				final int[] idx = new int[spatial.size()];
				for (int i = 0; i < idx.length; ++i)
					idx[i] = spatial.get(i);
				return idx;
			}
		}
		// fallback: last 3 axes
		return new int[]{numAxes - 3, numAxes - 2, numAxes - 1};
	}

	private static String parseUnit(final JsonObject ms) {
		final JsonArray axes = ms.getAsJsonArray("axes");
		if (axes != null) {
			for (int i = axes.size() - 1; i >= 0; --i) {
				final JsonObject ax = axes.get(i).getAsJsonObject();
				final String type = ax.has("type") ? ax.get("type").getAsString() : "space";
				if ("space".equals(type) && ax.has("unit"))
					return ax.get("unit").getAsString();
			}
		}
		return "px";
	}

	/**
	 * Downsampling factors for the {@link bdv.util.RandomAccessibleIntervalMipmapSource},
	 * normalized so that level-0 X equals 1. Level 0 therefore becomes
	 * {@code {1, 1, anisotropy}} and finer levels carry the pyramid factors, exactly
	 * reproducing the old hardcoded {@code computeScales} behaviour.
	 */
	public double[][] mipmapScales(final int numLevels) {
		final double ref = levelSpacingXYZ[0][0];
		final double[][] scales = new double[numLevels][3];
		for (int l = 0; l < numLevels; ++l) {
			final double[] sp = levelSpacingXYZ[Math.min(l, levelSpacingXYZ.length - 1)];
			scales[l] = new double[]{sp[0] / ref, sp[1] / ref, sp[2] / ref};
		}
		return scales;
	}

	/**
	 * Metres per spatial unit, for the unit names OME-NGFF uses (UDUNITS spells
	 * them out: {@code "micrometer"}, {@code "angstrom"}, …) plus the common short
	 * symbols. Used to express the voxel size in a unit BDV's scale bar knows.
	 */
	private static final Map<String, Double> METRES_PER_UNIT = new HashMap<>();
	static {
		final String[] names = {
				"yoctometer", "zeptometer", "attometer", "femtometer", "picometer", "angstrom",
				"nanometer", "nm", "micrometer", "micron", "um", "\u00b5m",
				"millimeter", "mm", "centimeter", "cm", "decimeter", "dm", "meter", "m",
				"decameter", "hectometer", "kilometer", "km",
				"megameter", "gigameter", "terameter", "petameter", "exameter", "zettameter", "yottameter"};
		final double[] metres = {
				1e-24, 1e-21, 1e-18, 1e-15, 1e-12, 1e-10,
				1e-9, 1e-9, 1e-6, 1e-6, 1e-6, 1e-6,
				1e-3, 1e-3, 1e-2, 1e-2, 1e-1, 1e-1, 1.0, 1.0,
				1e1, 1e2, 1e3, 1e3,
				1e6, 1e9, 1e12, 1e15, 1e18, 1e21, 1e24};
		for (int i = 0; i < names.length; ++i)
			METRES_PER_UNIT.put(names[i], metres[i]);
	}

	/** Metres per {@code u}, or {@code null} if it is not a known metric unit. */
	private static Double metresPerUnit(final String u) {
		String key = u.toLowerCase().replace("metre", "meter");
		if (key.endsWith("s"))
			key = key.substring(0, key.length() - 1);
		return METRES_PER_UNIT.get(key);
	}

	/** {@link #voxelDimensions(double, String)} with the size taken from the metadata. */
	public VoxelDimensions voxelDimensions(final double expansionFactor) {
		return voxelDimensions(expansionFactor, null);
	}

	/**
	 * Physical voxel size for the scale bar: the level-0 spacing divided by the
	 * (biological) expansion factor.
	 *
	 * <p>BDV's scale bar only recognises {@code nm / \u00b5m / mm / m / km} (it shifts the
	 * prefix itself to keep the label short) and prints any other unit string
	 * verbatim without shifting. Metric units are therefore converted to
	 * micrometres here, so a dataset labelled {@code "micrometer"}, {@code "nanometer"}
	 * or {@code "centimeter"} all give a correctly-scaled, correctly-labelled bar.
	 * Non-metric units (foot, inch, parsec, or the {@code "px"} fallback) are passed
	 * through unconverted.</p>
	 *
	 * @param override level-0 voxel size to use instead of the metadata's, for datasets
	 *        whose {@code multiscales} scale or unit is wrong: one number (isotropic) or
	 *        three ({@code x y z}), with an optional unit — {@code "535 nm"},
	 *        {@code "0.535"}, {@code "0.2 0.2 0.5 micrometer"}. Blank or {@code null}
	 *        uses the metadata.
	 */
	public VoxelDimensions voxelDimensions(final double expansionFactor, final String override) {

		double[] s0 = levelSpacingXYZ[0];
		String u = unit;
		final String source;
		if (override == null || override.trim().isEmpty()) {
			source = "metadata unit '" + unit + "'";
		} else {
			final double[] parsed = parseSize(override);
			s0 = new double[]{parsed[0], parsed[1], parsed[2]};
			final String parsedUnit = parseUnitToken(override);
			if (parsedUnit != null)
				u = parsedUnit;
			source = "override '" + override.trim() + "', metadata said "
					+ levelSpacingXYZ[0][0] + " " + unit;
		}

		final Double metres = metresPerUnit(u);
		final double toBar = (metres == null ? 1.0 : metres * 1e6) / expansionFactor;
		final String barUnit = metres == null ? u : "\u00b5m";
		System.out.println("Scale bar: " + s0[0] * toBar + " " + barUnit + "/px at level 0"
				+ " (" + source + ", expansion factor " + expansionFactor + ")");
		return new FinalVoxelDimensions(
				barUnit,
				new double[]{s0[0] * toBar, s0[1] * toBar, s0[2] * toBar});
	}

	/** The {x, y, z} numbers of a voxel-size override string. */
	private static double[] parseSize(final String override) {
		final List<Double> nums = new ArrayList<>();
		for (final String tok : override.trim().split("[,\\s]+")) {
			try {
				nums.add(Double.parseDouble(tok));
			} catch (final NumberFormatException e) {
				// a unit token, handled by parseUnitToken
			}
		}
		for (final double n : nums)
			if (!(n > 0))
				throw new IllegalArgumentException("Voxel size must be positive: '" + override + "'");
		if (nums.size() == 1)
			return new double[]{nums.get(0), nums.get(0), nums.get(0)};
		if (nums.size() == 3)
			return new double[]{nums.get(0), nums.get(1), nums.get(2)};
		throw new IllegalArgumentException(
				"Voxel size needs 1 (isotropic) or 3 (x y z) numbers and an optional unit, e.g. \"535 nm\": '"
						+ override + "'");
	}

	/** The unit token of a voxel-size override string, or {@code null} if it has none. */
	private static String parseUnitToken(final String override) {
		for (final String tok : override.trim().split("[,\\s]+")) {
			try {
				Double.parseDouble(tok);
			} catch (final NumberFormatException e) {
				return tok;
			}
		}
		return null;
	}

	/** Self-check: {@code java -cp target/classes org.janelia.flythrough.core.ZarrScaleMetadata} */
	public static void main(final String[] args) {
		// 500 nm voxels -> 0.5 µm; BDV then labels the bar in nm/µm as it sees fit
		check("nanometer", 500, 1.0, "\u00b5m", 0.5);
		// spelling / plural / short-symbol variants of the same thing
		check("nanometre", 500, 1.0, "\u00b5m", 0.5);
		check("nanometers", 500, 1.0, "\u00b5m", 0.5);
		check("nm", 500, 1.0, "\u00b5m", 0.5);
		// 3 µm voxels of a 30x expanded sample are 0.1 µm of original tissue
		check("micrometer", 3, 30.0, "\u00b5m", 0.1);
		check("centimeter", 2, 1.0, "\u00b5m", 20000);
		// unknown / non-metric units pass through untouched
		check("px", 1, 1.0, "px", 1);
		check("foot", 2, 1.0, "foot", 2);

		// --- voxel size override: metadata says 1 \u00b5m, dataset is really 535 nm ---
		check("micrometer", 1, 18.0, "\u00b5m", 0.535 / 18, "535 nm");
		check("micrometer", 1, 18.0, "\u00b5m", 0.535 / 18, "0.535");
		check("micrometer", 1, 1.0, "\u00b5m", 0.2, "0.2 0.2 0.5 micrometer");
		check("micrometer", 1, 1.0, "\u00b5m", 1.0, "  ");
		checkBad("micrometer", "0.2 0.5");
		checkBad("micrometer", "-1 nm");
		checkBad("micrometer", "nm");
		System.out.println("ZarrScaleMetadata self-check OK");
	}

	private static void check(final String unit, final double spacing, final double expansionFactor,
			final String expectUnit, final double expectSize) {
		check(unit, spacing, expansionFactor, expectUnit, expectSize, null);
	}

	private static void check(final String unit, final double spacing, final double expansionFactor,
			final String expectUnit, final double expectSize, final String override) {
		final ZarrScaleMetadata meta = new ZarrScaleMetadata(
				new double[][]{{spacing, spacing, spacing}}, unit, true);
		final VoxelDimensions vd = meta.voxelDimensions(expansionFactor, override);
		if (!expectUnit.equals(vd.unit()) || Math.abs(vd.dimension(0) - expectSize) > 1e-9 * expectSize)
			throw new AssertionError(unit + " -> " + vd.dimension(0) + " " + vd.unit()
					+ ", expected " + expectSize + " " + expectUnit);
	}

	/** A malformed override must be rejected, not silently ignored. */
	private static void checkBad(final String unit, final String override) {
		try {
			new ZarrScaleMetadata(new double[][]{{1, 1, 1}}, unit, true).voxelDimensions(1.0, override);
		} catch (final IllegalArgumentException expected) {
			return;
		}
		throw new AssertionError("accepted bad voxel size override '" + override + "'");
	}
}
