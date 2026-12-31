package com.helmd.meipiannowm;

import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 长按图片/视频 -> 下载无水印原文件。
 *
 * 维护三张弱表：
 *   URLS   View -> 资源 URL（由 Glide / SubsamplingScaleImageView / GSYVideoPlayer /
 *          VideoView 的 hook 写入）
 *   APP    View -> App 自己设的 OnLongClickListener（由 View.setOnLongClickListener hook 记录）
 *   OURS   View -> 已装过我们的长按监听
 *
 * 两条触发路径：
 *   1. View.setOnLongClickListener（ImageView 等默认 View 触摸链路有效）
 *   2. View.dispatchTouchEvent 触摸跟踪兜底（SubsamplingScaleImageView / PhotoView 这类
 *      自己吃触摸事件、不调用 View.onTouchEvent 的控件）
 * 两条路径用 LAST 做 1.5s 去重，避免一次长按触发两次。
 */
final class LongPressSaver {

    private static final String TAG = "MeipianNoWm";
    private static final long LONG_PRESS_MS = 550L;
    private static final float TOUCH_SLOP_PX = 30f;
    private static final long DEDUPE_MS = 1500L;

    private static final Object LOCK = new Object();
    private static final Map<View, String> URLS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, View.OnLongClickListener> APP = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Boolean> VIDEO_HINT = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Boolean> OURS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, float[]> TOUCH = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Long> LAST = Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile String lastVideoUrl;
    private static volatile long lastVideoTs;
    private static volatile String lastImageUrl;
    private static volatile long lastImageTs;

    private LongPressSaver() {
    }

    // ------------------------------------------------------------------ state

    static void remember(View v, String url) {
        if (v == null || url == null || url.isEmpty()) {
            return;
        }
        URLS.put(v, url);
    }

    static void rememberVideo(View v, String url) {
        if (v == null) {
            return;
        }
        VIDEO_HINT.put(v, Boolean.TRUE);
        if (url != null && !url.isEmpty()) {
            URLS.put(v, url);
        }
    }

    /** 播放器（无 View 关联，如 IjkMediaPlayer / MediaPlayer）调用时记下最近一次视频地址。 */
    static void noteVideoUrl(String url) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            return;
        }
        lastVideoUrl = url;
        lastVideoTs = System.currentTimeMillis();
    }

    static void noteImageUrl(String url) {
        if (url == null) {
            return;
        }
        lastImageUrl = url;
        lastImageTs = System.currentTimeMillis();
    }

    /** 悬浮按钮用：该 View 上记录的 URL。 */
    static String urlFor(View v) {
        return v == null ? null : URLS.get(v);
    }

    static boolean isVideoHint(View v) {
        return v != null && VIDEO_HINT.containsKey(v);
    }

    static String fallbackVideoUrl() {
        if (lastVideoUrl != null && System.currentTimeMillis() - lastVideoTs < 180000L) {
            return lastVideoUrl;
        }
        return null;
    }

    /** 悬浮按钮兜底：最近一次 Glide 加载的图片（5 分钟内）或最近视频地址。 */
    static String fallbackUrl() {
        if (lastImageUrl != null && System.currentTimeMillis() - lastImageTs < 300000L) {
            return lastImageUrl;
        }
        return fallbackVideoUrl();
    }

    static boolean hasUrl(View v) {
        return v != null && (URLS.containsKey(v) || VIDEO_HINT.containsKey(v));
    }

    /** 把 View 或它的祖先里记录的 URL 取出来。 */
    static String resolve(View v) {
        View cur = v;
        boolean videoHint = false;
        for (int i = 0; cur != null && i < 6; i++) {
            String u = URLS.get(cur);
            if (u != null) {
                return u;
            }
            if (VIDEO_HINT.containsKey(cur)) {
                videoHint = true;
            }
            ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        if (videoHint && lastVideoUrl != null
                && System.currentTimeMillis() - lastVideoTs < 180000L) {
            return lastVideoUrl;
        }
        return null;
    }

    // ---------------------------------------------------------------- trigger

    static final class Saver implements View.OnLongClickListener {
        private final View.OnLongClickListener orig;

        Saver(View.OnLongClickListener orig) {
            this.orig = orig;
        }

        @Override
        public boolean onLongClick(View v) {
            if (orig != null) {
                try {
                    if (orig.onLongClick(v)) {
                        return true;
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "orig longClick threw", t);
                }
            }
            return handle(v);
        }
    }

    /** 给 View 装我们的长按监听（保留并优先调用 App 原有的长按监听）。 */
    static void installListener(View v) {
        if (v == null) {
            return;
        }
        synchronized (LOCK) {
            if (Boolean.TRUE.equals(OURS.get(v))) {
                return;
            }
            OURS.put(v, Boolean.TRUE);
        }
        View.OnLongClickListener orig = APP.get(v);
        v.setOnLongClickListener(new Saver(orig));
    }

    /** View.setOnLongClickListener hook 的回调：记录 App 监听，并在需要时把我们的装回去。 */
    static void onSetLongClickListener(View v, Object listener) {
        if (v == null) {
            return;
        }
        if (listener instanceof Saver) {
            return;
        }
        if (listener instanceof View.OnLongClickListener) {
            APP.put(v, (View.OnLongClickListener) listener);
        } else {
            APP.remove(v);
        }
        if (hasUrl(v)) {
            OURS.remove(v);
            installListener(v);
        }
    }

    /** View.onAttachedToWindow hook 的回调：视频类控件先挂上监听，URL 之后由 setVideoURI/setUp 填。 */
    static void onAttach(View v) {
        if (v == null) {
            return;
        }
        String cn = v.getClass().getName().toLowerCase(java.util.Locale.ROOT);
        boolean videoLike = v instanceof android.widget.VideoView
                || cn.contains("video") || cn.contains("player");
        if (videoLike) {
            rememberVideo(v, null);
            installListener(v);
        } else if (hasUrl(v)) {
            installListener(v);
        }
    }

    // ------------------------------------------------------------ touch watch

    static void onTouch(View v, MotionEvent e) {
        if (v == null || e == null) {
            return;
        }
        if (!hasUrl(v) && resolve(v) == null) {
            return;
        }
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            TOUCH.put(v, new float[]{e.getDownTime(), e.getX(), e.getY(), 0f});
            return;
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            TOUCH.remove(v);
            return;
        }
        float[] st = TOUCH.get(v);
        if (st == null) {
            return;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            float dx = e.getX() - st[1];
            float dy = e.getY() - st[2];
            if (dx * dx + dy * dy > TOUCH_SLOP_PX * TOUCH_SLOP_PX) {
                st[3] = 1f;
            }
            return;
        }
        if (action == MotionEvent.ACTION_UP) {
            TOUCH.remove(v);
            if (st[3] == 0f && (e.getEventTime() - st[0]) >= LONG_PRESS_MS) {
                handle(v);
            }
        }
    }

    // ------------------------------------------------------------- action

    static boolean handle(View v) {
        if (v == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        Long last = LAST.get(v);
        if (last != null && now - last < DEDUPE_MS) {
            return true;
        }
        String url = resolve(v);
        if (url == null) {
            return false;
        }
        LAST.put(v, now);
        String clean = UrlSanitizer.sanitize(url);
        Log.i(TAG, "LONGPRESS " + v.getClass().getSimpleName() + " url=" + url
                + (clean.equals(url) ? "" : "  clean=" + clean));
        MediaDownloader.save(v.getContext(), url);
        return true;
    }
}