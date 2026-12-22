package com.basa.bashframe;

import android.graphics.*;
import android.os.Build;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Original -> bitmapa u veličini ekrana (samo u memoriji). */
final class Pics {
    /** box: najmanja veličina koju slika mora popuniti; null ako TV ne podržava format. */
    static Bitmap decode(byte[] data, int rot, final int boxW, final int boxH, final boolean fill) {
        try {
            if (Build.VERSION.SDK_INT >= 28) return modern(data, boxW, boxH, fill);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth <= 0) return null;
            boolean side = rot == 90 || rot == 270;
            int w = side ? o.outHeight : o.outWidth, h = side ? o.outWidth : o.outHeight;
            float k = scale(w, h, boxW, boxH, fill);
            // Nikad manje od potrebnog: uzorak se smanjuje samo dok slika ostaje veća od ekrana.
            int sample = 1;
            while (sample * 2 * k <= 1f) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (b == null) return null;
            float rest = Math.min(1f, k * sample);
            if (rot == 0 && rest > 0.99f) return b;
            Matrix m = new Matrix();
            m.postScale(rest, rest);
            m.postRotate(rot);
            Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            if (r != b) b.recycle();
            return r;
        } catch (OutOfMemoryError | Exception e) { return null; }
    }

    @android.annotation.TargetApi(28)
    private static Bitmap modern(byte[] data, final int boxW, final int boxH, final boolean fill) throws IOException {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data)), (d, info, s) -> {
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            float k = scale(w, h, boxW, boxH, fill);
            if (k < 1f) d.setTargetSize(Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)));
            d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
    }

    private static float scale(int w, int h, int boxW, int boxH, boolean fill) {
        float a = boxW / (float) w, b = boxH / (float) h;
        float k = fill ? Math.max(a, b) : Math.min(a, b);
        // Panorame: ograniči ukupnu veličinu bitmape na ~16 MP
        float max = (float) Math.sqrt(16000000.0 / ((double) w * h));
        return Math.min(1f, Math.min(k, max));
    }

    /** Zamućena pozadina: mala kopija koju ekran sam razvuče. */
    static Bitmap backdrop(Bitmap b) {
        Bitmap s = Bitmap.createScaledBitmap(b, 32, 18, true);
        int[] p = new int[32 * 18], q = new int[p.length];
        s.getPixels(p, 0, 32, 0, 0, 32, 18);
        for (int pass = 0; pass < 2; pass++) {
            for (int y = 0; y < 18; y++) for (int x = 0; x < 32; x++) {
                int r = 0, g = 0, l = 0, n = 0;
                for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) {
                    int yy = y + dy, xx = x + dx;
                    if (yy < 0 || yy > 17 || xx < 0 || xx > 31) continue;
                    int c = p[yy * 32 + xx];
                    r += Color.red(c); g += Color.green(c); l += Color.blue(c); n++;
                }
                q[y * 32 + x] = Color.rgb(r / n, g / n, l / n);
            }
            System.arraycopy(q, 0, p, 0, p.length);
        }
        return Bitmap.createBitmap(p, 32, 18, Bitmap.Config.ARGB_8888);
    }

    private Pics() {}
}
