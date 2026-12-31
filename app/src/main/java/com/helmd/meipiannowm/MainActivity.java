package com.helmd.meipiannowm;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.ScrollView;
import android.widget.TextView;

/** 模块说明页（模块 App 自身，不是被注入的目标）。 */
public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView tv = new TextView(this);
        tv.setText("美篇 · 无水印模块（libxposed API 102）\n\n"
                + "作用范围（scope.list）：\n"
                + "  com.lanjingren.ivwen\n\n"
                + "在 LSPosed 中启用本模块并勾选「美篇」后，重启美篇生效。\n\n"
                + "功能：\n"
                + "  1. URL 层：把带七牛水印样式尾缀（-s3-cC-q-wm:...:watermark/1/image/...）的\n"
                + "     图片/视频地址还原成原对象地址，App 自身的保存动作将得到无水印结果。\n"
                + "  2. App 层：对 save*/download* 入口做 URL 参数清洗与日志记录；\n"
                + "     watermark 状态 getter 强制返回 false。\n"
                + "  3. NVS 层（实验性）：跳过美摄 SDK 的 add/set watermark 调用。\n"
                + "  4. 长按保存：在美篇内长按图片/视频（约 0.6 秒）即可把去水印原文件保存到\n"
                + "     相册/美篇无水印（图片 Pictures，视频 Movies）。\n"
                + "  5. 悬浮按钮：每个页面右侧有「保存无水印」按钮，点一下保存当前可见的图片/视频。\n"
                + "  6. 去广告：广告域名 DNS 黑洞 + 广告 SDK load/show 跳过 + 开屏广告页跳过。\n"
                + "  7. 分享链接去追踪：剪贴板/分享文本里的美篇链接自动去掉 first_share_* 等参数。\n\n"
                + "日志 tag：MeipianNoWm（LSPosed 日志页可查）。\n");
        tv.setTextSize(13f);
        tv.setGravity(Gravity.START);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad, pad, pad);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        setContentView(sv);
    }
}
