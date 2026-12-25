package io.github.gassanhirra.depthlauncher;

/** A small QR encoder: capital letters, digits and $%*+-./: only, up to 61 characters, error correction M. */
final class Qr {
    private Qr() { }

    private static final String CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:";

    /** modules[y][x], true = dark. No quiet zone. */
    static boolean[][] encode(String s) {
        int ver = s.length() <= 38 ? 2 : 3;
        if (s.length() > 61) throw new IllegalArgumentException("too long");
        int dataLen = ver == 2 ? 28 : 44, ecLen = ver == 2 ? 16 : 26, n = 17 + 4 * ver;

        // Data bits: mode, length, pairs of characters, terminator, padding.
        StringBuilder b = new StringBuilder();
        bits(b, 2, 4);
        bits(b, s.length(), 9);
        for (int i = 0; i < s.length(); i += 2) {
            int a = CHARS.indexOf(s.charAt(i));
            if (a < 0) throw new IllegalArgumentException("character");
            if (i + 1 < s.length()) {
                int c = CHARS.indexOf(s.charAt(i + 1));
                if (c < 0) throw new IllegalArgumentException("character");
                bits(b, a * 45 + c, 11);
            } else bits(b, a, 6);
        }
        bits(b, 0, Math.min(4, dataLen * 8 - b.length()));
        while (b.length() % 8 != 0) b.append('0');
        for (int pad = 0xEC; b.length() < dataLen * 8; pad ^= 0xEC ^ 0x11) bits(b, pad, 8);
        int[] data = new int[dataLen];
        for (int i = 0; i < dataLen; i++) data[i] = Integer.parseInt(b.substring(i * 8, i * 8 + 8), 2);
        for (int e : ecc(data, ecLen)) bits(b, e, 8);
        bits(b, 0, 7); // remainder bits of versions 2 and 3

        boolean[][] m = new boolean[n][n], fixed = new boolean[n][n];
        for (int i = 0; i < n; i++) { set(m, fixed, 6, i, i % 2 == 0); set(m, fixed, i, 6, i % 2 == 0); }
        finder(m, fixed, 3, 3); finder(m, fixed, n - 4, 3); finder(m, fixed, 3, n - 4);
        int al = n - 7;
        for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++)
            set(m, fixed, al + dx, al + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
        format(m, fixed, 0);

        int bit = 0;
        for (int right = n - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int v = 0; v < n; v++) for (int j = 0; j < 2; j++) {
                int x = right - j, y = ((right + 1) & 2) == 0 ? n - 1 - v : v;
                if (!fixed[y][x] && bit < b.length()) m[y][x] = b.charAt(bit++) == '1';
            }
        }

        boolean[][] best = null;
        int bestScore = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] t = new boolean[n][];
            for (int y = 0; y < n; y++) t[y] = m[y].clone();
            for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) if (!fixed[y][x] && masked(mask, x, y)) t[y][x] ^= true;
            format(t, fixed, mask);
            int score = penalty(t);
            if (score < bestScore) { bestScore = score; best = t; }
        }
        return best;
    }

    private static void bits(StringBuilder b, int v, int len) { for (int i = len - 1; i >= 0; i--) b.append((v >> i & 1) == 1 ? '1' : '0'); }

    private static void set(boolean[][] m, boolean[][] f, int x, int y, boolean dark) { m[y][x] = dark; f[y][x] = true; }

    private static void finder(boolean[][] m, boolean[][] f, int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) for (int dx = -4; dx <= 4; dx++) {
            int x = cx + dx, y = cy + dy, d = Math.max(Math.abs(dx), Math.abs(dy));
            if (x >= 0 && y >= 0 && x < m.length && y < m.length) set(m, f, x, y, d != 2 && d != 4);
        }
    }

    private static void format(boolean[][] m, boolean[][] f, int mask) {
        int data = mask, rem = data; // level M is 00
        for (int i = 0; i < 10; i++) rem = rem << 1 ^ (rem >> 9) * 0x537;
        int bits = (data << 10 | rem) ^ 0x5412, n = m.length;
        for (int i = 0; i <= 5; i++) set(m, f, 8, i, (bits >> i & 1) == 1);
        set(m, f, 8, 7, (bits >> 6 & 1) == 1);
        set(m, f, 8, 8, (bits >> 7 & 1) == 1);
        set(m, f, 7, 8, (bits >> 8 & 1) == 1);
        for (int i = 9; i < 15; i++) set(m, f, 14 - i, 8, (bits >> i & 1) == 1);
        for (int i = 0; i < 8; i++) set(m, f, n - 1 - i, 8, (bits >> i & 1) == 1);
        for (int i = 8; i < 15; i++) set(m, f, 8, n - 15 + i, (bits >> i & 1) == 1);
        set(m, f, 8, n - 8, true);
    }

    private static boolean masked(int k, int x, int y) {
        switch (k) {
            case 0: return (x + y) % 2 == 0;
            case 1: return y % 2 == 0;
            case 2: return x % 3 == 0;
            case 3: return (x + y) % 3 == 0;
            case 4: return (x / 3 + y / 2) % 2 == 0;
            case 5: return x * y % 2 + x * y % 3 == 0;
            case 6: return (x * y % 2 + x * y % 3) % 2 == 0;
            default: return ((x + y) % 2 + x * y % 3) % 2 == 0;
        }
    }

    private static int penalty(boolean[][] m) {
        int n = m.length, p = 0, dark = 0;
        for (int d = 0; d < 2; d++) for (int a = 0; a < n; a++) {
            int run = 0;
            StringBuilder line = new StringBuilder();
            for (int i = 0; i < n; i++) {
                boolean v = d == 0 ? m[a][i] : m[i][a];
                line.append(v ? '1' : '0');
                run = i > 0 && line.charAt(i - 1) == line.charAt(i) ? run + 1 : 1;
                if (run == 5) p += 3; else if (run > 5) p++;
                if (d == 0 && v) dark++;
            }
            for (String s : new String[]{"10111010000", "00001011101"})
                for (int i = line.indexOf(s); i >= 0; i = line.indexOf(s, i + 1)) p += 40;
        }
        for (int y = 0; y < n - 1; y++) for (int x = 0; x < n - 1; x++)
            if (m[y][x] == m[y][x + 1] && m[y][x] == m[y + 1][x] && m[y][x] == m[y + 1][x + 1]) p += 3;
        return p + Math.abs(dark * 20 - n * n * 10) / (n * n) * 10;
    }

    /** Reed-Solomon error correction words. */
    private static int[] ecc(int[] data, int len) {
        int[] gen = new int[len];
        gen[len - 1] = 1;
        int root = 1;
        for (int i = 0; i < len; i++) {
            for (int j = 0; j < len; j++) gen[j] = mul(gen[j], root) ^ (j + 1 < len ? gen[j + 1] : 0);
            root = mul(root, 2);
        }
        int[] r = new int[len];
        for (int d : data) {
            int f = d ^ r[0];
            System.arraycopy(r, 1, r, 0, len - 1);
            r[len - 1] = 0;
            for (int i = 0; i < len; i++) r[i] ^= mul(gen[i], f);
        }
        return r;
    }

    private static int mul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) z = z << 1 ^ (z >> 7) * 0x11D ^ (y >> i & 1) * x;
        return z;
    }
}
