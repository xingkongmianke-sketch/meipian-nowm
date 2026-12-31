package com.helmd.meipiannowm;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 把原始（已去水印样式）的图片/视频下载到系统相册。
 * 不依赖 App 内部类；跳转、重定向、MIME 自适应；API29+ 走 MediaStore，
 * API26-28 写公共 Pictures/Movies 后触发媒体扫描。
 */
final class MediaDownloader {

    private static final String TAG = "MeipianNoWm";
    private static final String FOLDER = "美篇无水印";
    private static final ConcurrentHashMap<String, Boolean> INFLIGHT = new ConcurrentHashMap<>();

    private MediaDownloader() {
    }

    static void save(final Context ctx, final String rawUrl) {
        if (ctx == null || rawUrl == null || rawUrl.isEmpty()) {
            return;
        }
        final String url = UrlSanitizer.sanitize(rawUrl);
        if (url == null || url.isEmpty()) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        if (!UrlSanitizer.looksLikeHttpUrl(url)) {
            // 本地文件 / file:// 路径：直接把文件拷进相册
            final String path = url.startsWith("file://") ? url.substring("file://".length()) : url;
            Thread lt = new Thread(() -> {
                try (InputStream in = new java.io.FileInputStream(path)) {
                    String lower = path.toLowerCase(Locale.ROOT);
                    boolean video = lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".m4v") || lower.endsWith(".mkv");
                    writeToGallery(app, in, fileName(path, null, video), null, video);
                    toast(app, "已保存无水印" + (video ? "视频" : "图片") + " → 相册/" + FOLDER);
                    Log.i(TAG, "SAVED-LOCAL " + path);
                } catch (Throwable e) {
                    Log.e(TAG, "local copy failed: " + path, e);
                    toast(app, "下载失败：" + e.getMessage());
                }
            }, "nowm-dl-local");
            lt.start();
            return;
        }
        if (INFLIGHT.putIfAbsent(url, Boolean.TRUE) != null) {
            toast(ctx, "正在下载，请稍候…");
            return;
        }
        Thread t = new Thread(() -> {
            InputStream in = null;
            HttpURLConnection conn = null;
            try {
                URL u = new URL(url);
                for (int hop = 0; hop < 4; hop++) {
                    conn = (HttpURLConnection) u.openConnection();
                    conn.setInstanceFollowRedirects(false);
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(30000);
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
                    conn.setRequestProperty("Referer", "https://www.meipian.cn/");
                    int code = conn.getResponseCode();
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        String loc = conn.getHeaderField("Location");
                        conn.disconnect();
                        if (loc == null) {
                            throw new IllegalStateException("redirect without Location");
                        }
                        u = new URL(u, loc);
                        continue;
                    }
                    if (code / 100 != 2) {
                        throw new IllegalStateException("HTTP " + code);
                    }
                    in = conn.getInputStream();
                    String ct = conn.getContentType();
                    boolean video = isVideo(url, ct);
                    String name = fileName(url, ct, video);
                    writeToGallery(app, in, name, ct, video);
                    toast(app, "已保存无水印" + (video ? "视频" : "图片") + " → 相册/" + FOLDER);
                    Log.i(TAG, "SAVED " + url + " -> " + name);
                    return;
                }
                throw new IllegalStateException("too many redirects");
            } catch (Throwable e) {
                Log.e(TAG, "download failed: " + url, e);
                toast(app, "下载失败：" + e.getMessage());
            } finally {
                try {
                    if (in != null) {
                        in.close();
                    }
                } catch (Throwable ignored) {
                }
                if (conn != null) {
                    conn.disconnect();
                }
                INFLIGHT.remove(url);
            }
        }, "nowm-dl");
        t.start();
    }

    private static void writeToGallery(Context ctx, InputStream in, String name, String ct, boolean video) throws Exception {
        ContentResolver cr = ctx.getContentResolver();
        String mime = mimeOf(ct, name, video);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, (video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES) + "/" + FOLDER);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri coll = video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            Uri item = cr.insert(coll, v);
            if (item == null) {
                throw new IllegalStateException("MediaStore insert returned null");
            }
            try (OutputStream os = cr.openOutputStream(item)) {
                if (os == null) {
                    throw new IllegalStateException("openOutputStream null");
                }
                copy(in, os);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(item, done, null, null);
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES), FOLDER);
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IllegalStateException("mkdirs failed " + dir);
            }
            File f = new File(dir, name);
            try (FileOutputStream os = new FileOutputStream(f)) {
                copy(in, os);
            }
            MediaScannerConnection.scanFile(ctx, new String[]{f.getAbsolutePath()}, new String[]{mime}, null);
        }
    }

    private static void copy(InputStream in, OutputStream os) throws Exception {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            os.write(buf, 0, n);
        }
        os.flush();
    }

    private static boolean isVideo(String url, String ct) {
        String l = url.toLowerCase(Locale.ROOT);
        if (l.contains(".mp4") || l.contains(".mov") || l.contains(".m3u8") || l.contains(".flv") || l.contains(".mkv") || l.contains(".m4v")) {
            return true;
        }
        String c = ct == null ? "" : ct.toLowerCase(Locale.ROOT);
        return c.startsWith("video/");
    }

    private static String mimeOf(String ct, String name, boolean video) {
        if (ct != null && ct.contains("/") && !ct.toLowerCase(Locale.ROOT).contains("octet-stream")) {
            String m = ct.split(";")[0].trim();
            if (m.startsWith("image/") || m.startsWith("video/")) {
                return m;
            }
        }
        String l = name.toLowerCase(Locale.ROOT);
        if (l.endsWith(".png")) {
            return "image/png";
        }
        if (l.endsWith(".webp")) {
            return "image/webp";
        }
        if (l.endsWith(".gif")) {
            return "image/gif";
        }
        if (l.endsWith(".mp4")) {
            return "video/mp4";
        }
        if (l.endsWith(".mov")) {
            return "video/quicktime";
        }
        return video ? "video/mp4" : "image/jpeg";
    }

    private static String fileName(String url, String ct, boolean video) {
        String ext = "jpg";
        String lower = url.toLowerCase(Locale.ROOT);
        String[] exts = {".jpeg", ".jpg", ".png", ".webp", ".gif", ".heic", ".mp4", ".mov", ".m4v", ".mkv", ".flv"};
        for (String e : exts) {
            if (lower.contains(e)) {
                ext = e.substring(1);
                break;
            }
        }
        if (ct != null) {
            String c = ct.toLowerCase(Locale.ROOT);
            if (c.contains("png")) {
                ext = "png";
            } else if (c.contains("webp")) {
                ext = "webp";
            } else if (c.contains("gif")) {
                ext = "gif";
            } else if (c.contains("quicktime")) {
                ext = "mov";
            } else if (c.contains("video") && !lower.contains(".mp4")) {
                ext = video ? "mp4" : ext;
            }
        }
        return "nowm_" + System.currentTimeMillis() + "." + ext;
    }

    private static void toast(Context ctx, String msg) {
        try {
            new Handler(Looper.getMainLooper()).post(() -> {
                try {
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }
}