package com.ali.tvturk;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Logos des chaînes : téléchargés une fois, gardés en mémoire. */
final class Logos {
    interface Callback {
        void onLogo(Drawable d);
    }

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final Map<String, Bitmap> CACHE = new LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Bitmap> e) {
            return size() > 60;
        }
    };
    private static final Set<String> FAILED = new HashSet<String>();

    private Logos() {}

    static void get(final Context ctx, final String url, final int height, final Callback cb) {
        synchronized (CACHE) {
            Bitmap b = CACHE.get(url);
            if (b != null) {
                cb.onLogo(drawable(ctx, b, height));
                return;
            }
            if (FAILED.contains(url)) return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                Bitmap b = null;
                HttpURLConnection con = null;
                try {
                    con = (HttpURLConnection) new URL(url).openConnection();
                    con.setConnectTimeout(8000);
                    con.setReadTimeout(8000);
                    con.setInstanceFollowRedirects(true);
                    InputStream in = con.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0 && out.size() < 2000000) out.write(buf, 0, n);
                    byte[] data = out.toByteArray();
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(data, 0, data.length, o);
                    int sample = 1;
                    while (o.outHeight / (sample * 2) >= height) sample *= 2;
                    o = new BitmapFactory.Options();
                    o.inSampleSize = sample;
                    b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
                } catch (Exception ignored) {
                } finally {
                    if (con != null) con.disconnect();
                }
                final Bitmap fb = b;
                synchronized (CACHE) {
                    if (fb != null) CACHE.put(url, fb); else FAILED.add(url);
                }
                if (fb != null) H.post(new Runnable() {
                    @Override
                    public void run() {
                        cb.onLogo(drawable(ctx, fb, height));
                    }
                });
            }
        }).start();
    }

    private static Drawable drawable(Context ctx, Bitmap b, int height) {
        BitmapDrawable d = new BitmapDrawable(ctx.getResources(), b);
        int w = b.getHeight() == 0 ? height : Math.min(height * 3, b.getWidth() * height / b.getHeight());
        d.setBounds(0, 0, w, height);
        return d;
    }
}
