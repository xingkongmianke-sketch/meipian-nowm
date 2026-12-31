package com.helmd.meipiannowm;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 分享链接去追踪：把美篇分享链接里的追踪参数剥掉。
 *
 * 例：
 *   https://www.meipian.cn/example1?first_share_to=copy_link&share_depth=1&first_share_uid=123456
 * -> https://www.meipian.cn/example1
 *
 * 同时清理剪贴板/分享 Intent 文本里夹带的任意美篇链接，非美篇域名一律不动。
 */
public final class ShareLinkCleaner {

    private static final Pattern URL_PATTERN = Pattern.compile("https?://[^\\s\"'<>，。；、）】》]+");

    private static final Set<String> TRACKING_KEYS = new HashSet<>(Arrays.asList(
            "first_share_to", "first_share_uid", "share_depth", "share_from",
            "share_user_id", "share_token", "share_id", "share_type", "share_to",
            "share_uid", "fromuid", "from", "from_source", "isappinstalled",
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
            "spm", "ref", "referrer", "source", "channel", "invite_code", "inviter"
    ));

    private ShareLinkCleaner() {
    }

    /** 清理文本中所有美篇链接的追踪参数。 */
    public static String clean(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        if (text.indexOf("meipian") < 0) {
            return text;
        }
        Matcher m = URL_PATTERN.matcher(text);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        boolean changed = false;
        while (m.find()) {
            String origin = m.group();
            String fixed = cleanUrl(origin);
            if (!fixed.equals(origin)) {
                changed = true;
                sb.append(text, last, m.start()).append(fixed);
                last = m.end();
            }
        }
        if (!changed) {
            return text;
        }
        sb.append(text, last, text.length());
        return sb.toString();
    }

    /** 清理单条 URL；只处理 meipian.cn / meipian.me 域。 */
    public static String cleanUrl(String url) {
        if (url == null || url.isEmpty()) {
            return url;
        }
        int q = url.indexOf('?');
        if (q < 0) {
            return url;
        }
        String head = url.substring(0, q);
        String host = hostOf(head).toLowerCase(Locale.ROOT);
        if (!(host.equals("meipian.cn") || host.endsWith(".meipian.cn")
                || host.equals("meipian.me") || host.endsWith(".meipian.me"))) {
            return url;
        }
        String frag = "";
        int hash = url.indexOf('#', q);
        String query = hash >= 0 ? url.substring(q + 1, hash) : url.substring(q + 1);
        if (hash >= 0) {
            frag = url.substring(hash);
        }
        String[] parts = query.split("&");
        StringBuilder kept = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) {
                continue;
            }
            int eq = p.indexOf('=');
            String key = (eq >= 0 ? p.substring(0, eq) : p).toLowerCase(Locale.ROOT);
            if (TRACKING_KEYS.contains(key)) {
                continue;
            }
            if (kept.length() > 0) {
                kept.append('&');
            }
            kept.append(p);
        }
        return kept.length() == 0 ? head + frag : head + "?" + kept + frag;
    }

    private static String hostOf(String url) {
        int s = url.indexOf("://");
        if (s < 0) {
            return "";
        }
        String rest = url.substring(s + 3);
        int slash = rest.indexOf('/');
        if (slash >= 0) {
            rest = rest.substring(0, slash);
        }
        int colon = rest.indexOf(':');
        if (colon >= 0) {
            rest = rest.substring(0, colon);
        }
        int at = rest.lastIndexOf('@');
        if (at >= 0) {
            rest = rest.substring(at + 1);
        }
        return rest;
    }
}