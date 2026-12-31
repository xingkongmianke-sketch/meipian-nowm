package com.helmd.meipiannowm;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 在美篇每个 Activity 的 content 视图上挂一个“保存无水印”悬浮按钮。
 * 点击后：在当前窗口可见的视图里找 URL 映射（Glide/大图/视频 hook 写入的），
 * 取可见面积最大的那个；找不到就用最近一次加载的地址。下载由 MediaDownloader 直连完成，
 * 不依赖 App 自己的保存链路，所以一定拿到的是去掉水印参数后的原地址。
 */
public final class SaveButton {

    private static final String TAG = "MeipianNoWm";
    private static final String BTN_TAG = "nowm_save_btn";

    private SaveButton() {
    }

    public static void attach(final Activity a) {
        try {
            ViewGroup content = a.findViewById(android.R.id.content);
            if (content == null || content.findViewWithTag(BTN_TAG) != null) {
                return;
            }
            int dp = Math.max(1, Math.round(a.getResources().getDisplayMetrics().density));
            TextView tv = new TextView(a);
            tv.setTag(BTN_TAG);
            tv.setText("保存无水印");
            tv.setTextColor(Color.WHITE);
            tv.setTextSize(12f);
            tv.setPadding(dp * 4, dp * 2, dp * 4, dp * 2);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xD9000000);
            bg.setCornerRadius(dp * 5);
            bg.setStroke(1, 0x66FFFFFF);
            tv.setBackground(bg);
            tv.setElevation(dp * 3);
            tv.setOnClickListener(v -> saveCurrent(a));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.END | Gravity.CENTER_VERTICAL);
            lp.setMargins(0, 0, dp, 0);
            content.addView(tv, lp);
            Log.i(TAG, "save button attached to " + a.getClass().getSimpleName());
        } catch (Throwable t) {
            Log.e(TAG, "attach save button failed", t);
        }
    }

    public static void saveCurrent(Activity a) {
        try {
            String url = pick(a);
            if (url == null) {
                Toast.makeText(a, "没找到可保存的图片/视频", Toast.LENGTH_SHORT).show();
                Log.w(TAG, "BUTTON no media url found in " + a.getClass().getSimpleName());
                return;
            }
            Log.i(TAG, "BUTTON save url=" + url + " clean=" + UrlSanitizer.sanitize(url));
            MediaDownloader.save(a, url);
        } catch (Throwable t) {
            Log.e(TAG, "saveCurrent failed", t);
        }
    }

    private static String pick(Activity a) {
        View root = a.getWindow().getDecorView();
        List<View> found = new ArrayList<>();
        collect(root, found);
        String best = null;
        long bestArea = -1;
        for (View v : found) {
            if (!v.isShown()) {
                continue;
            }
            Rect r = new Rect();
            if (!v.getGlobalVisibleRect(r)) {
                continue;
            }
            long area = (long) r.width() * r.height();
            String u = LongPressSaver.urlFor(v);
            if (u == null && LongPressSaver.isVideoHint(v)) {
                u = LongPressSaver.fallbackVideoUrl();
            }
            if (u == null) {
                continue;
            }
            if (area > bestArea) {
                bestArea = area;
                best = u;
            }
        }
        if (best == null) {
            best = LongPressSaver.fallbackUrl();
        }
        return best;
    }

    private static void collect(View v, List<View> out) {
        if (v == null) {
            return;
        }
        if (LongPressSaver.urlFor(v) != null || LongPressSaver.isVideoHint(v)) {
            out.add(v);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collect(g.getChildAt(i), out);
            }
        }
    }
}
