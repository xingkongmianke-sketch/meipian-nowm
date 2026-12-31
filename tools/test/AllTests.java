import com.helmd.meipiannowm.UrlSanitizer;
import com.helmd.meipiannowm.ShareLinkCleaner;
import com.helmd.meipiannowm.AdBlocker;

public class AllTests {
    static int pass, fail;
    static void eq(String name, Object got, Object want) {
        if (java.util.Objects.equals(want, got)) { pass++; System.out.println("PASS  " + name); }
        else { fail++; System.out.println("FAIL  " + name + "\n      want: " + want + "\n      got : " + got); }
    }
    public static void main(String[] a) {
        // 真实页面里抓到的水印 URL（meipian-watermark query）
        String base = "https://ss-mpvolc.meipian.me/users/<user-id>/<file-id>.jpeg";
        String wm = "?meipian-watermark/bucket/ivwen/key/dXNlcnMvNjQwMTcxMDUvYTBlODFlNGM0YzJlNDA3N2I1ZGFjZmQ5ZmNlMzAzMzZzb2lfX2pwZWcuaGVpYw==/nickname/5LqV6ZW_57qi77yI5aSP56aP5YWo77yJ/userid/NjQwMTcxMDU=/sign/c08da882459fa74408d8e45ebfadf94c";
        eq("meipian-watermark stripped", UrlSanitizer.sanitize(base + wm), base);
        eq("isWatermarked true", UrlSanitizer.isWatermarked(base + wm), true);

        // 分享链接去追踪
        String share = "https://www.meipian.cn/example1?first_share_to=copy_link&share_depth=1&first_share_uid=123456";
        eq("share link -> clean", ShareLinkCleaner.clean(share), "https://www.meipian.cn/example1");
        eq("share text clean", ShareLinkCleaner.clean("看这篇 " + share + " 谢谢"),
                "看这篇 https://www.meipian.cn/example1 谢谢");
        eq("other host untouched", ShareLinkCleaner.clean("https://example.com/a?first_share_to=x"),
                "https://example.com/a?first_share_to=x");
        eq("keep non-tracking param", ShareLinkCleaner.clean("https://www.meipian.cn/example1?share_depth=1&id=7"),
                "https://www.meipian.cn/example1?id=7");

        // 去广告判定
        eq("ad host anythink", AdBlocker.isAdHost("adx.anythinktech.com"), true);
        eq("ad host pangle", AdBlocker.isAdHost("log-api.pangolin-sdk-toutiao.com"), true);
        eq("normal host", AdBlocker.isAdHost("www.meipian.cn"), false);
        eq("ad sdk class", AdBlocker.isAdSdkClass("com.anythink.core.api.ATSDK"), true);
        eq("ad activity", AdBlocker.isAdActivity("com.lanjingren.ivwen.ui.advertising.OpeningScreenAdvertisingActivity"), true);
        eq("normal activity", AdBlocker.isAdActivity("com.lanjingren.ivwen.MainActivity"), false);

        System.out.println("pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
