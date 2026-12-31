package com.helmd.meipiannowm;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 去广告策略（纯逻辑，无 Android 依赖，便于单测）：
 *   1. 广告域名匹配（DNS 层返回 127.0.0.1 快速失败）
 *   2. 广告 SDK 类名前缀匹配（load*Ad / show*Ad 方法跳过）
 *   3. 广告 Activity 类名匹配（onResume 时 finish）
 *
 * 域名与 SDK 前缀取自美篇 11.5.3 的 mx.data string 表：
 *   anythinktech.com / anythink.net / pangolin-sdk-toutiao*.com / statisticslinks.com /
 *   com.qumeng.advlib.com / com.anythink.* / com.qq.e.* / com.bytedance.sdk.openadsdk.*
 */
public final class AdBlocker {

    private static final List<String> HOST_SUFFIXES = Arrays.asList(
            "anythink.net",
            "anythinktech.com",
            "statisticslinks.com",
            "pangolin-sdk-toutiao.com",
            "pangolin-sdk-toutiao-b.com",
            "pangolin-sdk-toutiao1.com",
            "ad.toutiao.com",
            "ads.toutiao.com",
            "gdt.qq.com",
            "gdtimg.com",
            "ugdtimg.com",
            "qumeng.advlib.com",
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "adservice.google.com",
            "applovin.com",
            "vungle.com",
            "chartboost.com",
            "mintegral.net",
            "sigmob.com"
    );

    private static final List<String> SDK_PREFIXES = Arrays.asList(
            "com.anythink.",
            "com.qq.e.",
            "com.bytedance.sdk.openadsdk."
    );

    private AdBlocker() {
    }

    public static boolean isAdHost(String host) {
        if (host == null) {
            return false;
        }
        String h = host.toLowerCase(Locale.ROOT);
        if (h.endsWith(".")) {
            h = h.substring(0, h.length() - 1);
        }
        for (String s : HOST_SUFFIXES) {
            if (h.equals(s) || h.endsWith("." + s)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isAdSdkClass(String className) {
        if (className == null) {
            return false;
        }
        for (String p : SDK_PREFIXES) {
            if (className.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /** 开屏/插屏/激励等广告 Activity 的类名判定（美篇自身的广告页在 ...ui.advertising 包）。 */
    public static boolean isAdActivity(String className) {
        if (className == null) {
            return false;
        }
        String n = className.toLowerCase(Locale.ROOT);
        return n.contains(".advertising.") || n.endsWith("adactivity") || n.contains("splashad");
    }

    /** loadAd / showAd 一类方法：命中则跳过调用。 */
    public static boolean isAdLoadOrShowMethod(String methodName) {
        if (methodName == null) {
            return false;
        }
        String m = methodName.toLowerCase(Locale.ROOT);
        return m.contains("loadad") || m.contains("showad");
    }
}