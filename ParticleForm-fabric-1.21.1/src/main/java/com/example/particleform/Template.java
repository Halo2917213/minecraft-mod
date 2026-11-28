package com.example.particleform;

/** A list of coloured texels in "pixel" units (1 px = 1/16 block). */
final class Template {
	static final int HEAD = 0, BODY = 1, R_ARM = 2, L_ARM = 3, R_LEG = 4, L_LEG = 5, NONE = -1;
	static final int CAP = 4096;

	final int count;
	final byte[] part;
	final float[] x, y, z, r, g, b, size;

	private Template(Builder s) {
		count = s.n;
		part = java.util.Arrays.copyOf(s.part, count);
		x = java.util.Arrays.copyOf(s.x, count);
		y = java.util.Arrays.copyOf(s.y, count);
		z = java.util.Arrays.copyOf(s.z, count);
		r = java.util.Arrays.copyOf(s.r, count);
		g = java.util.Arrays.copyOf(s.g, count);
		b = java.util.Arrays.copyOf(s.b, count);
		size = java.util.Arrays.copyOf(s.size, count);
	}

	static final class Builder {
		int n;
		final byte[] part = new byte[CAP];
		final float[] x = new float[CAP], y = new float[CAP], z = new float[CAP];
		final float[] r = new float[CAP], g = new float[CAP], b = new float[CAP], size = new float[CAP];

		void add(int p, float px, float py, float pz, float cr, float cg, float cb, float sz) {
			if (n >= CAP) return;
			part[n] = (byte) p;
			x[n] = px; y[n] = py; z[n] = pz;
			r[n] = cr; g[n] = cg; b[n] = cb;
			size[n] = sz;
			n++;
		}

		Template build() {
			return new Template(this);
		}
	}
}
