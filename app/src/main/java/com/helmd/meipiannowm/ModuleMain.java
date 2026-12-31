package com.helmd.meipiannowm;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.media.MediaPlayer;
import android.net.Uri;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.VideoView;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.net.URL;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 美篇 (com.lanjingren.ivwen) 无水印模块 — libxposed API 102 (LSPosed modern API).
 *
 * 三层策略：
 *   1. URL 层：把 CDN 上带水印的“样式尾缀”还原成原图/原视频地址
 *      （七牛样式 -s3-cC-q-wm:...:watermark/1/image/... 等）。
 *   2. App 层：对已知保存/下载入口做日志 + URL 参数清洗，并强制把
 *      “是否加水印”的布尔开关读成 false。
 *   3. NVS 层（美摄 SDK，小视频客户端加水印路径）：跳过 watermark 相关
 *      的 add/set 调用（实验性，真机需自行验证）。
 *
 * 所有 hook 均为 PROTECTIVE 异常模式：hooker 抛异常时按未 hook 继续。
 */
public final class ModuleMain extends XposedModule {

    private static final String TAG = "MeipianNoWm";
    private static final String TARGET_PKG = "com.lanjingren.ivwen";

    /** 防止重复安装（onPackageReady 在部分场景会多次回调）。 */
    private static volatile boolean installed;

    private static final AtomicInteger REWRITES = new AtomicInteger();
    private static final ThreadLocal<String> TL_GLIDE = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> IN_AD_WATCH = new ThreadLocal<>();
    private static final Set<String> SEEN_AD_CLASSES =
            Collections.synchronizedSet(new HashSet<String>());
    private static final int MAX_LOG_URLS = 80;

    // 仅在类名里出现这些片段时才扫描其方法（避免对全量类做反射）
    private static final String[] MARKER_CLASS_HINTS = {
            "save", "download", "Download", "Watermark", "watermark", "WaterMark", "water_mark"
    };

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        log(Log.INFO, TAG, "onModuleLoaded process=" + param.getProcessName()
                + " api=" + getApiVersion() + " framework=" + getFrameworkName() + " " + getFrameworkVersion());
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!TARGET_PKG.equals(param.getPackageName())) {
            return;
        }
        if (installed) {
            return;
        }
        installed = true;
        ClassLoader cl = param.getClassLoader();
        log(Log.INFO, TAG, "onPackageReady pkg=" + param.getPackageName() + " cl=" + cl);
        installUrlHooks(cl);
        installAppHooks(cl);
        installLongPressHooks(cl);
        installActivityHooks(cl);
        installShareHooks(cl);
        installAdHooks(cl);
        installNvsHooks(cl);
        log(Log.INFO, TAG, "hooks installed, rewrites pending");
    }

    // ---------------------------------------------------------------------
    // 1) URL 层
    // ---------------------------------------------------------------------

    private void installUrlHooks(ClassLoader cl) {
        // 标准库
        hookCtorWithString(cl, "java.net.URL");
        hookCtorWithString(cl, "java.net.URI");
        // OkHttp
        hookMethodByName(cl, "okhttp3.HttpUrl", "parse", String.class);
        hookMethodByName(cl, "okhttp3.Request$Builder", "url", String.class);
        Class<?> httpUrl = load(cl, "okhttp3.HttpUrl");
        if (httpUrl != null) {
            hookMethodByParam(cl, "okhttp3.Request$Builder", "url", httpUrl);
        }
        // Glide
        hookCtorWithString(cl, "com.bumptech.glide.load.model.GlideUrl");
        hookCtorWithUrl(cl, "com.bumptech.glide.load.model.GlideUrl");
    }

    private void hookCtorWithString(ClassLoader cl, String className) {
        try {
            Class<?> c = load(cl, className);
            if (c == null) {
                log(Log.WARN, TAG, "class not found: " + className);
                return;
            }
            Constructor<?> ctor = null;
            try {
                ctor = c.getDeclaredConstructor(String.class);
            } catch (NoSuchMethodException ignored) {
            }
            if (ctor == null) {
                log(Log.WARN, TAG, "no (String) ctor on " + className);
                return;
            }
            installSanitizerHook(ctor);
            log(Log.INFO, TAG, "hooked " + className + "(String)");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook ctor failed " + className, t);
        }
    }

    private void hookCtorWithUrl(ClassLoader cl, String className) {
        try {
            Class<?> c = load(cl, className);
            if (c == null) {
                return;
            }
            Constructor<?> ctor = null;
            try {
                ctor = c.getDeclaredConstructor(URL.class);
            } catch (NoSuchMethodException ignored) {
            }
            if (ctor == null) {
                return;
            }
            hook(ctor).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                List<Object> args = chain.getArgs();
                Object a0 = args.isEmpty() ? null : args.get(0);
                if (a0 instanceof URL) {
                    String s = a0.toString();
                    String clean = UrlSanitizer.sanitize(s);
                    if (!clean.equals(s)) {
                        noteRewrite("GlideUrl(URL)", s, clean);
                        Object[] na = args.toArray(new Object[0]);
                        na[0] = new URL(clean);
                        return chain.proceed(na);
                    }
                }
                return chain.proceed();
            });
            log(Log.INFO, TAG, "hooked " + className + "(URL)");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook ctor(URL) failed " + className, t);
        }
    }

    private void hookMethodByName(ClassLoader cl, String className, String methodName, Class<?>... params) {
        try {
            Class<?> c = load(cl, className);
            if (c == null) {
                log(Log.WARN, TAG, "class not found: " + className);
                return;
            }
            Method m = null;
            try {
                m = c.getDeclaredMethod(methodName, params);
            } catch (NoSuchMethodException ignored) {
            }
            if (m == null) {
                log(Log.WARN, TAG, "no method " + className + "." + methodName + "(" + params[0].getSimpleName() + ")");
                return;
            }
            installSanitizerHook(m);
            log(Log.INFO, TAG, "hooked " + className + "." + methodName);
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook method failed " + className + "." + methodName, t);
        }
    }

    private void hookMethodByParam(ClassLoader cl, String className, String methodName, Class<?> param) {
        try {
            Class<?> c = load(cl, className);
            if (c == null) {
                return;
            }
            Method m = null;
            for (Method mm : c.getDeclaredMethods()) {
                if (mm.getName().equals(methodName) && mm.getParameterTypes().length == 1
                        && mm.getParameterTypes()[0] == param) {
                    m = mm;
                    break;
                }
            }
            if (m == null) {
                return;
            }
            final Method target = m;
            hook(target).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                List<Object> args = chain.getArgs();
                Object a0 = args.isEmpty() ? null : args.get(0);
                if (a0 != null) {
                    String s = a0.toString();
                    String clean = UrlSanitizer.sanitize(s);
                    if (!clean.equals(s)) {
                        noteRewrite("Request.Builder.url(HttpUrl)", s, clean);
                        // 直接走上层 String 版本更省事：把 args[0] 换成 HttpUrl.parse(clean)
                        Object[] na = args.toArray(new Object[0]);
                        Object newHttpUrl = parseHttpUrl(cl, clean);
                        if (newHttpUrl != null) {
                            na[0] = newHttpUrl;
                            return chain.proceed(na);
                        }
                    }
                }
                return chain.proceed();
            });
            log(Log.INFO, TAG, "hooked " + className + "." + methodName + "(HttpUrl)");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook method(HttpUrl) failed " + className + "." + methodName, t);
        }
    }

    private Object parseHttpUrl(ClassLoader cl, String url) {
        try {
            Class<?> h = load(cl, "okhttp3.HttpUrl");
            if (h == null) {
                return null;
            }
            Method parse = h.getDeclaredMethod("parse", String.class);
            return parse.invoke(null, url);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 通用：拦截执行体，把任意 String 入参里带水印的 http URL 替换成原地址后继续。 */
    private void installSanitizerHook(Executable ex) {
        hook(ex).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
            List<Object> args = chain.getArgs();
            Object[] newArgs = null;
            for (int i = 0; i < args.size(); i++) {
                Object a = args.get(i);
                if (a instanceof String) {
                    String s = (String) a;
                    if (UrlSanitizer.isWatermarked(s)) {
                        String clean = UrlSanitizer.sanitize(s);
                        if (newArgs == null) {
                            newArgs = args.toArray(new Object[0]);
                        }
                        newArgs[i] = clean;
                        noteRewrite(chain.getExecutable().toString(), s, clean);
                    }
                }
            }
            if (newArgs == null) {
                return chain.proceed();
            }
            return chain.proceed(newArgs);
        });
    }

    private void noteRewrite(String where, String before, String after) {
        int n = REWRITES.incrementAndGet();
        if (n <= MAX_LOG_URLS) {
            log(Log.INFO, TAG, "REWRITE#" + n + " [" + where + "] " + before + "  =>  " + after);
        }
    }

    // ---------------------------------------------------------------------
    // 2) App 层：保存/下载入口 + 水印开关 getter
    // ---------------------------------------------------------------------

    private void installAppHooks(ClassLoader cl) {
        hookClassByHints(cl, "com.lanjingren.ivwen.mpmine.media.MineMediaPreviewActivity");
        hookClassByHints(cl, "com.lanjingren.ivwen.tools.DownloadManager");
        hookClassByHints(cl, "com.lanjingren.ivwen.mpcommon.JSDownloadVideo");
        hookClassByHints(cl, "com.lanjingren.ivwen.mpcommon.JSDownloadVideo$Companion");
        hookWatermarkSwitches(cl, "com.lanjingren.ivwen.mpmine.sidebar.setting.common.MineCommonSettingModel");
        hookWatermarkSwitches(cl, "com.lanjingren.ivwen.mpmine.sidebar.settYng.common.MineCommonSettingModel");
    }

    /**
     * 已知业务类的 save / download 方法：记录 + 清洗入参里的 URL 字符串。
     */
    private void hookClassByHints(ClassLoader cl, String className) {
        try {
            Class<?> c = load(cl, className);
            if (c == null) {
                log(Log.WARN, TAG, "app class not found: " + className);
                return;
            }
            int n = 0;
            for (Method m : c.getDeclaredMethods()) {
                String lname = m.getName().toLowerCase(Locale.ROOT);
                if (!(lname.contains("save") || lname.contains("download"))) {
                    continue;
                }
                installAppTraceHook(m);
                n++;
            }
            log(Log.INFO, TAG, "app hooks on " + className + " methods=" + n);
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hookClassByHints failed " + className, t);
        }
    }

    private void installAppTraceHook(Method m) {
        hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
            log(Log.INFO, TAG, "CALL " + chain.getExecutable());
            List<Object> args = chain.getArgs();
            Object[] newArgs = null;
            for (int i = 0; i < args.size(); i++) {
                Object a = args.get(i);
                if (a instanceof String) {
                    String s = (String) a;
                    if (UrlSanitizer.isWatermarked(s)) {
                        String clean = UrlSanitizer.sanitize(s);
                        if (newArgs == null) {
                            newArgs = args.toArray(new Object[0]);
                        }
                        newArgs[i] = clean;
                        noteRewrite("app-save-arg", s, clean);
                    }
                }
            }
            if (newArgs == null) {
                return chain.proceed();
            }
            return chain.proceed(newArgs);
        });
    }

    /**
     * 把 “是否加水印/水印状态” 的 getter 强行读成 false/0。
     * 只对名字里带 watermark/water_mark/waterMark 的方法下手，setter 原样放行。
     */
    private void hookWatermarkSwitches(ClassLoader cl, String className) {
        try {
            Class<?> c = load(cl, className);
            if (c == null) {
                return;
            }
            int n = 0;
            for (Method m : c.getDeclaredMethods()) {
                String lname = m.getName().toLowerCase(Locale.ROOT);
                if (!(lname.contains("watermark") || lname.contains("water_mark") || lname.contains("watermarkstate"))) {
                    continue;
                }
                boolean isGetter = (lname.startsWith("get") || lname.startsWith("is"))
                        && m.getParameterTypes().length == 0
                        && (m.getReturnType() == boolean.class || m.getReturnType() == Boolean.class
                        || m.getReturnType() == int.class || m.getReturnType() == Integer.class);
                if (!isGetter) {
                    continue;
                }
                hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    log(Log.INFO, TAG, "SWITCH->false " + chain.getExecutable());
                    if (chain.getExecutable() instanceof Method) {
                        Class<?> rt = ((Method) chain.getExecutable()).getReturnType();
                        return defaultValue(rt);
                    }
                    return null;
                });
                n++;
            }
            log(Log.INFO, TAG, "watermark switch getters patched on " + className + " n=" + n);
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hookWatermarkSwitches failed " + className, t);
        }
    }

    // ---------------------------------------------------------------------
    // 3) NVS（美摄 SDK）客户端加水印：跳过 watermark 的 add/set/append 调用
    // ---------------------------------------------------------------------

    private void installNvsHooks(ClassLoader cl) {
        String[] candidates = {
                "com.meicam.sdk.NvsTimeline",
                "com.meicam.sdk.NvsStreamingContext",
                "com.meicam.sdk.NvsTimelineWatermark",
                "com.meicam.effect.sdk.NvsEffectSdkContext",
                "com.lanjingren.ivwen.video.meishe.MSVideoView"
        };
        for (String cn : candidates) {
            try {
                Class<?> c = load(cl, cn);
                if (c == null) {
                    continue;
                }
                int n = 0;
                for (Method m : c.getDeclaredMethods()) {
                    String lname = m.getName().toLowerCase(Locale.ROOT);
                    if (!lname.contains("watermark")) {
                        continue;
                    }
                    // add/append/set/enable/update/insert：直接跳过调用
                    boolean mutator = lname.startsWith("add") || lname.startsWith("append")
                            || lname.startsWith("set") || lname.startsWith("enable")
                            || lname.startsWith("update") || lname.startsWith("insert");
                    final Class<?> rt = m.getReturnType();
                    if (mutator) {
                        hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                            log(Log.INFO, TAG, "NVS SKIP " + chain.getExecutable());
                            return defaultValue(rt);
                        });
                        n++;
                    } else {
                        hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                            log(Log.INFO, TAG, "NVS PASS " + chain.getExecutable());
                            if (rt == boolean.class || rt == Boolean.class) {
                                return Boolean.FALSE;
                            }
                            return chain.proceed();
                        });
                        n++;
                    }
                }
                if (n > 0) {
                    log(Log.INFO, TAG, "NVS watermark methods hooked on " + cn + " n=" + n);
                }
            } catch (Throwable t) {
                log(Log.ERROR, TAG, "installNvsHooks failed " + cn, t);
            }
        }
    }

    private static Object defaultValue(Class<?> rt) {
        if (rt == void.class || rt == Void.class || !rt.isPrimitive()) {
            return null;
        }
        if (rt == boolean.class) {
            return Boolean.FALSE;
        }
        if (rt == byte.class) {
            return (byte) 0;
        }
        if (rt == short.class) {
            return (short) 0;
        }
        if (rt == char.class) {
            return '\0';
        }
        if (rt == int.class) {
            return 0;
        }
        if (rt == long.class) {
            return 0L;
        }
        if (rt == float.class) {
            return 0f;
        }
        if (rt == double.class) {
            return 0d;
        }
        return null;
    }

    // ---------------------------------------------------------------------
    // 4) 长按图片/视频 -> 下载无水印原文件
    // ---------------------------------------------------------------------

    private static String urlOf(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof CharSequence) {
            String s = o.toString();
            return UrlSanitizer.looksLikeHttpUrl(s) ? s : null;
        }
        String s;
        try {
            s = o.toString();
        } catch (Throwable t) {
            return null;
        }
        return UrlSanitizer.looksLikeHttpUrl(s) ? s : null;
    }

    private void installLongPressHooks(ClassLoader cl) {
        // ---- View 触摸链路：监听记录 / 长按兜底 / 视频控件挂载
        try {
            Method setLl = View.class.getDeclaredMethod("setOnLongClickListener", View.OnLongClickListener.class);
            hook(setLl).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                Object arg = chain.getArg(0);
                Object r = chain.proceed();
                // proceed 之后再判：App 刚设置的监听若把我们盖掉，这里立刻把包装器装回去
                if (self instanceof View && !(arg instanceof LongPressSaver.Saver)) {
                    LongPressSaver.onSetLongClickListener((View) self, arg);
                }
                return r;
            });
            log(Log.INFO, TAG, "hooked View.setOnLongClickListener");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook setOnLongClickListener failed", t);
        }

        try {
            Method dt = View.class.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
            hook(dt).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                Object a0 = chain.getArg(0);
                if (self instanceof View && a0 instanceof MotionEvent) {
                    try {
                        LongPressSaver.onTouch((View) self, (MotionEvent) a0);
                    } catch (Throwable ignored) {
                    }
                }
                return chain.proceed();
            });
            log(Log.INFO, TAG, "hooked View.dispatchTouchEvent");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook dispatchTouchEvent failed", t);
        }

        try {
            Method aw = View.class.getDeclaredMethod("onAttachedToWindow");
            hook(aw).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                if (self instanceof View) {
                    try {
                        LongPressSaver.onAttach((View) self);
                    } catch (Throwable ignored) {
                    }
                }
                return chain.proceed();
            });
            log(Log.INFO, TAG, "hooked View.onAttachedToWindow");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook onAttachedToWindow failed", t);
        }

        hookGlide(cl);
        hookSubsampling(cl);
        hookVideoPlayers(cl);
    }

    // ---- Glide: RequestBuilder.into(ImageView) 把 URL 绑到 ImageView
    private void hookGlide(ClassLoader cl) {
        try {
            Class<?> rb = load(cl, "com.bumptech.glide.RequestBuilder");
            if (rb != null) {
                Method into = null;
                for (Method m : rb.getDeclaredMethods()) {
                    if (m.getName().equals("into") && m.getParameterCount() == 1
                            && m.getParameterTypes()[0] == ImageView.class) {
                        into = m;
                        break;
                    }
                }
                if (into != null) {
                    hook(into).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        String model = extractGlideModel(chain.getThisObject());
                        if (model == null) {
                            model = TL_GLIDE.get();
                        }
                        Object ret = chain.proceed();
                        if (model != null && chain.getArg(0) instanceof View) {
                            View v = (View) chain.getArg(0);
                            LongPressSaver.remember(v, model);
                            LongPressSaver.noteImageUrl(model);
                            LongPressSaver.installListener(v);
                            if (REWRITES.get() < MAX_LOG_URLS) {
                                log(Log.INFO, TAG, "IMAGE->VIEW " + model);
                            }
                        }
                        return ret;
                    });
                    log(Log.INFO, TAG, "hooked Glide RequestBuilder.into(ImageView)");
                }
            }
            Class<?> rm = load(cl, "com.bumptech.glide.RequestManager");
            if (rm != null) {
                hookGlideLoad(rm, Object.class);
                hookGlideLoad(rm, String.class);
            }
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hookGlide failed", t);
        }
    }

    private void hookGlideLoad(Class<?> rm, Class<?> param) {
        try {
            Method m = rm.getDeclaredMethod("load", param);
            hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                String u = urlOf(chain.getArg(0));
                if (u != null) {
                    TL_GLIDE.set(u);
                }
                return chain.proceed();
            });
        } catch (NoSuchMethodException ignored) {
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hookGlideLoad failed " + param.getSimpleName(), t);
        }
    }

    private static String extractGlideModel(Object builder) {
        if (builder == null) {
            return null;
        }
        for (Class<?> c = builder.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!f.getName().equals("model")) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    return urlOf(f.get(builder));
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    // ---- SubsamplingScaleImageView（大图查看器）
    private void hookSubsampling(ClassLoader cl) {
        try {
            Class<?> ssi = load(cl, "com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView");
            if (ssi == null) {
                log(Log.WARN, TAG, "SubsamplingScaleImageView not found");
                return;
            }
            int n = 0;
            for (Method m : ssi.getDeclaredMethods()) {
                if (!m.getName().equals("setImage") || m.getParameterCount() < 1) {
                    continue;
                }
                Class<?> p0 = m.getParameterTypes()[0];
                if (!p0.getName().endsWith("ImageSource")) {
                    continue;
                }
                hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    String url = null;
                    Object src = chain.getArg(0);
                    if (src != null) {
                        try {
                            Method gu = src.getClass().getMethod("getUri");
                            Object u = gu.invoke(src);
                            if (u != null) {
                                url = u.toString();
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    Object ret = chain.proceed();
                    if (url != null && chain.getThisObject() instanceof View) {
                        View v = (View) chain.getThisObject();
                        LongPressSaver.remember(v, url);
                        LongPressSaver.installListener(v);
                        log(Log.INFO, TAG, "BIGIMAGE->VIEW " + url);
                    }
                    return ret;
                });
                n++;
            }
            log(Log.INFO, TAG, "hooked SubsamplingScaleImageView.setImage x" + n);
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hookSubsampling failed", t);
        }
    }

    // ---- 视频播放器：VideoView / MediaPlayer / ijk / GSY
    private void hookVideoPlayers(ClassLoader cl) {
        try {
            Method svu = VideoView.class.getDeclaredMethod("setVideoURI", Uri.class);
            hook(svu).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object a0 = chain.getArg(0);
                Object self = chain.getThisObject();
                if (self instanceof View && a0 != null) {
                    LongPressSaver.rememberVideo((View) self, a0.toString());
                    LongPressSaver.installListener((View) self);
                    log(Log.INFO, TAG, "VIDEOV->VIEW " + a0);
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook VideoView.setVideoURI failed", t);
        }
        try {
            Method svp = VideoView.class.getDeclaredMethod("setVideoPath", String.class);
            hook(svp).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object a0 = chain.getArg(0);
                Object self = chain.getThisObject();
                if (self instanceof View && a0 != null) {
                    LongPressSaver.rememberVideo((View) self, a0.toString());
                    LongPressSaver.installListener((View) self);
                    log(Log.INFO, TAG, "VIDEOV->VIEW " + a0);
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook VideoView.setVideoPath failed", t);
        }
        try {
            Method sds = MediaPlayer.class.getDeclaredMethod("setDataSource", String.class);
            hook(sds).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object a0 = chain.getArg(0);
                if (a0 instanceof String) {
                    LongPressSaver.noteVideoUrl((String) a0);
                }
                return chain.proceed();
            });
            log(Log.INFO, TAG, "hooked MediaPlayer.setDataSource");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook MediaPlayer.setDataSource failed", t);
        }
        try {
            Class<?> ijk = load(cl, "tv.danmaku.ijk.media.player.IjkMediaPlayer");
            if (ijk != null) {
                Method sds = ijk.getDeclaredMethod("setDataSource", String.class);
                hook(sds).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object a0 = chain.getArg(0);
                    if (a0 instanceof String) {
                        LongPressSaver.noteVideoUrl((String) a0);
                    }
                    return chain.proceed();
                });
                log(Log.INFO, TAG, "hooked IjkMediaPlayer.setDataSource");
            }
        } catch (Throwable t) {
            log(Log.WARN, TAG, "hook IjkMediaPlayer skipped: " + t);
        }
        String[] gsy = {
                "com.shuyu.gsyvideoplayer.video.base.GSYVideoPlayer",
                "com.shuyu.gsyvideoplayer.video.base.GSYBaseVideoPlayer",
                "com.shuyu.gsyvideoplayer.video.StandardGSYVideoPlayer"
        };
        for (String cn : gsy) {
            try {
                Class<?> c = load(cl, cn);
                if (c == null) {
                    continue;
                }
                int n = 0;
                for (Method m : c.getDeclaredMethods()) {
                    if (!m.getName().startsWith("setUp") || m.getParameterCount() == 0) {
                        continue;
                    }
                    hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        String url = null;
                        for (Object a : chain.getArgs()) {
                            if (a instanceof String && UrlSanitizer.looksLikeHttpUrl((String) a)) {
                                url = (String) a;
                                break;
                            }
                        }
                        Object self = chain.getThisObject();
                        if (url != null && self instanceof View) {
                            LongPressSaver.rememberVideo((View) self, url);
                            LongPressSaver.installListener((View) self);
                            log(Log.INFO, TAG, "GSY->VIEW " + url);
                        }
                        return chain.proceed();
                    });
                    n++;
                }
                log(Log.INFO, TAG, "hooked " + cn + " setUp* x" + n);
            } catch (Throwable t) {
                log(Log.WARN, TAG, "hook GSY failed " + cn + ": " + t);
            }
        }
    }

    // ---------------------------------------------------------------------
    // 5) 悬浮“保存无水印”按钮 + 广告 Activity 跳过
    // ---------------------------------------------------------------------

    private void installActivityHooks(ClassLoader cl) {
        try {
            Method onResume = Activity.class.getDeclaredMethod("onResume");
            hook(onResume).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof Activity) {
                    Activity a = (Activity) self;
                    try {
                        if (AdBlocker.isAdActivity(a.getClass().getName())) {
                            log(Log.INFO, TAG, "AD-ACTIVITY finish " + a.getClass().getName());
                            a.finish();
                        } else {
                            SaveButton.attach(a);
                        }
                    } catch (Throwable t) {
                        log(Log.ERROR, TAG, "activity hook error", t);
                    }
                }
                return r;
            });
            log(Log.INFO, TAG, "hooked Activity.onResume (button + ad activity)");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook Activity.onResume failed", t);
        }
    }

    // ---------------------------------------------------------------------
    // 6) 分享链接去追踪（剪贴板 / Intent EXTRA_TEXT）
    // ---------------------------------------------------------------------

    private void installShareHooks(ClassLoader cl) {
        try {
            Method spc = ClipboardManager.class.getDeclaredMethod("setPrimaryClip", ClipData.class);
            hook(spc).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object a0 = chain.getArg(0);
                if (a0 instanceof ClipData) {
                    ClipData cd = (ClipData) a0;
                    for (int i = 0; i < cd.getItemCount(); i++) {
                        CharSequence t = cd.getItemAt(i).getText();
                        if (t == null) {
                            continue;
                        }
                        String clean = ShareLinkCleaner.clean(t.toString());
                        if (!clean.equals(t.toString())) {
                            Object[] na = chain.getArgs().toArray();
                            CharSequence label = cd.getDescription() != null ? cd.getDescription().getLabel() : "text";
                            na[0] = ClipData.newPlainText(label, clean);
                            log(Log.INFO, TAG, "SHARE-LINK clean clipboard: " + clean);
                            return chain.proceed(na);
                        }
                    }
                }
                return chain.proceed();
            });
            log(Log.INFO, TAG, "hooked ClipboardManager.setPrimaryClip");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook setPrimaryClip failed", t);
        }
        hookIntentExtra(String.class);
        hookIntentExtra(CharSequence.class);
    }

    private void hookIntentExtra(Class<?> valueClass) {
        try {
            Method pe = Intent.class.getDeclaredMethod("putExtra", String.class, valueClass);
            hook(pe).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object k = chain.getArg(0);
                Object v = chain.getArg(1);
                if (k instanceof String && v != null) {
                    String key = (String) k;
                    if (Intent.EXTRA_TEXT.equals(key) || Intent.EXTRA_SUBJECT.equals(key)) {
                        String s = v.toString();
                        String clean = ShareLinkCleaner.clean(s);
                        if (!clean.equals(s)) {
                            Object[] na = chain.getArgs().toArray();
                            na[1] = clean;
                            log(Log.INFO, TAG, "SHARE-LINK clean intent extra(" + key + "): " + clean);
                            return chain.proceed(na);
                        }
                    }
                }
                return chain.proceed();
            });
            log(Log.INFO, TAG, "hooked Intent.putExtra(" + valueClass.getSimpleName() + ")");
        } catch (Throwable t) {
            log(Log.WARN, TAG, "hook Intent.putExtra(" + valueClass.getSimpleName() + ") skipped: " + t);
        }
    }

    // ---------------------------------------------------------------------
    // 7) 去广告：DNS 黑洞 + 广告 SDK load/show 跳过
    // ---------------------------------------------------------------------

    private void installAdHooks(ClassLoader cl) {
        try {
            Method gbn = InetAddress.class.getDeclaredMethod("getAllByName", String.class);
            hook(gbn).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object a0 = chain.getArg(0);
                if (a0 instanceof String && AdBlocker.isAdHost((String) a0)) {
                    log(Log.INFO, TAG, "AD-DNS block " + a0);
                    return new InetAddress[]{InetAddress.getByAddress(new byte[]{127, 0, 0, 1})};
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook InetAddress.getAllByName failed", t);
        }
        try {
            Method gb = InetAddress.class.getDeclaredMethod("getByName", String.class);
            hook(gb).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object a0 = chain.getArg(0);
                if (a0 instanceof String && AdBlocker.isAdHost((String) a0)) {
                    log(Log.INFO, TAG, "AD-DNS block " + a0);
                    return InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook InetAddress.getByName failed", t);
        }
        try {
            Method lc = ClassLoader.class.getDeclaredMethod("loadClass", String.class, boolean.class);
            hook(lc).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object nm = chain.getArg(0);
                Object res = chain.proceed();
                if (nm instanceof String && res instanceof Class && AdBlocker.isAdSdkClass((String) nm)) {
                    Boolean busy = IN_AD_WATCH.get();
                    if (busy == null || !busy) {
                        IN_AD_WATCH.set(Boolean.TRUE);
                        try {
                            hookAdSdkClass((Class<?>) res);
                        } finally {
                            IN_AD_WATCH.set(Boolean.FALSE);
                        }
                    }
                }
                return res;
            });
            log(Log.INFO, TAG, "hooked ClassLoader.loadClass (ad sdk watch)");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook ClassLoader.loadClass failed", t);
        }
    }

    private void hookAdSdkClass(Class<?> c) {
        try {
            if (!SEEN_AD_CLASSES.add(c.getName())) {
                return;
            }
            int n = 0;
            for (Method m : c.getDeclaredMethods()) {
                if (!AdBlocker.isAdLoadOrShowMethod(m.getName())) {
                    continue;
                }
                final Class<?> rt = m.getReturnType();
                hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    log(Log.INFO, TAG, "ADSKIP " + chain.getExecutable());
                    return defaultValue(rt);
                });
                n++;
            }
            if (n > 0) {
                log(Log.INFO, TAG, "ad methods skipped on " + c.getName() + " x" + n);
            }
        } catch (Throwable t) {
            log(Log.WARN, TAG, "hookAdSdkClass failed " + c.getName() + ": " + t);
        }
    }

    // ---------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------

    private static Class<?> load(ClassLoader cl, String name) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable t) {
            return null;
        }
    }
}