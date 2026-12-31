package com.helmd.meipiannowm;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java URL sanitizer: turns a watermarked CDN URL back into the original
 * object URL. No Android APIs so it can be unit-tested on a desktop JVM.
 *
 * Mechanisms observed in 美篇 11.5.3 (com.lanjingren.ivwen 7555, mx/爱加密 shell):
 *
 *  - Qiniu "style" tail appended right after the media extension, e.g.
 *      https://cdn/xxx.jpg-s3-cC-q-wm:200:200:200:200:q75:watermark/1/image/dGh1bWJsb2dvbmV3LnBuZw==/dissolve/100/gravity/SouthEast/dx/1/dy/1/ws/0.22|watermark/1/image/dmlkZW9faWNvbi5wbmc=/dissolve/100/gravity/Center/dx/0/dy/0/ws/0.54.jpg
 *    "thumblogonew.png" (dGh1bWJsb2dvbmV3LnBuZw==) and "video_icon.png"
 *    (dmlkZW9faWNvbi5wbmc=) are the overlay pictures baked in by the CDN.
 *
 *  - Qiniu fop query directives (?imageMogr2/... / ?watermark/...).
 *
 * Only tails that actually carry a watermark are stripped. Plain resize/quality
 * styles (-s3-cC-q:... etc.) are left untouched so thumbnails keep working.
 */
public final class UrlSanitizer {

    private UrlSanitizer() {
    }

    /** <any>.<media ext> then -style / !style / @style, no more ?/# inside. */
    private static final Pattern STYLE_TAIL = Pattern.compile(
            "^(.*?\\.(?:jpe?g|png|gif|webp|bmp|heic|heif|mp4|m4v|mov|mkv|flv|ts|mp3|m4a))\\s*[-!@]([^?#]*)$",
            Pattern.CASE_INSENSITIVE);

    /** Does this style token carry a watermark overlay? */
    private static final Pattern WATERMARK_TOKEN = Pattern.compile(
            "(?i)(watermark|wmark|(?:^|[-_/:=])wm(?:[-_:]|$)|q-wm|x-wm|[\\u4e00-\\u9fff]?\\u6c34\\u5370)");

    /** Qiniu fop directives that are processing (not authentication) and can be dropped. */
    private static final Pattern FOP_DIRECTIVE = Pattern.compile(
            "(?i)^(imageMogr2|imageView2|imageAve|imageslim|imagesyd|imageInfo|exif|watermark|wmark|vframe|avthumb|avthumb2|videoMogr|fops?|imageMogr)(=|/|$)");

    private static final Pattern URLISH = Pattern.compile("(?i)^(https?:)?//");

    public static boolean looksLikeHttpUrl(String s) {
        return s != null && URLISH.matcher(s).find();
    }

    /**
     * @return sanitized URL, or the input itself when there is nothing to strip.
     *         Never null for a non-null input.
     */
    public static String sanitize(String url) {
        if (url == null) {
            return null;
        }
        String s = url.trim();
        if (s.isEmpty() || !looksLikeHttpUrl(s)) {
            return url;
        }

        String fragment = "";
        int hash = s.indexOf('#');
        if (hash >= 0) {
            fragment = s.substring(hash);
            s = s.substring(0, hash);
        }

        int q = s.indexOf('?');
        String path = q >= 0 ? s.substring(0, q) : s;
        String query = q >= 0 ? s.substring(q + 1) : null;

        // 1) query directives: drop watermark / fop-processing params, keep auth params
        if (query != null) {
            String kept = filterQuery(query);
            if (kept == null) {
                s = path;
                query = null;
            } else if (!kept.equals(query)) {
                s = path + "?" + kept;
                query = kept;
            }
        }

        // 2) trailing style after the media extension
        Matcher m = STYLE_TAIL.matcher(path);
        if (m.matches() && WATERMARK_TOKEN.matcher(m.group(2)).find()) {
            String base = m.group(1);
            s = query != null ? base + "?" + query : base;
        }

        return s + fragment;
    }

    /** true when sanitize() would change the URL. */
    public static boolean isWatermarked(String url) {
        if (url == null) {
            return false;
        }
        return !sanitize(url).equals(url);
    }

    private static String filterQuery(String query) {
        String[] parts = query.split("&", -1);
        List<String> kept = new ArrayList<>();
        for (String p : parts) {
            if (p.isEmpty()) {
                continue;
            }
            String key = p;
            int eq = p.indexOf('=');
            if (eq >= 0) {
                key = p.substring(0, eq);
            }
            boolean drop = FOP_DIRECTIVE.matcher(key).find()
                    || WATERMARK_TOKEN.matcher(p).find();
            if (!drop) {
                kept.add(p);
            }
        }
        if (kept.isEmpty()) {
            return null;
        }
        return String.join("&", kept);
    }

    /** Debug helper: lower-case form, only used by logging in the module. */
    static String describe(String url) {
        if (url == null) {
            return "null";
        }
        String c = sanitize(url);
        return c.equals(url)
                ? "unchanged " + url.substring(0, Math.min(url.length(), 200))
                : "REWRITE " + lo(url) + " -> " + c.substring(0, Math.min(c.length(), 200));
    }

    private static String lo(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}