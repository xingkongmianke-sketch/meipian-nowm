import com.helmd.meipiannowm.UrlSanitizer;

public class UrlSanitizerTest {
    static int pass, fail;
    static void eq(String name, String got, String want) {
        if (java.util.Objects.equals(want, got)) { pass++; System.out.println("PASS  " + name); }
        else { fail++; System.out.println("FAIL  " + name + "\n      want: " + want + "\n      got : " + got); }
    }
    public static void main(String[] a) {
        String base = "https://cdn.meipian.cn/2024/01/01/abc123.jpg";
        eq("plain url unchanged", UrlSanitizer.sanitize(base), base);
        String wm = base + "-s3-cC-q-wm:200:200:200:200:q75:watermark/1/image/dGh1bWJsb2dvbmV3LnBuZw==/dissolve/100/gravity/SouthEast/dx/1/dy/1/ws/0.22|watermark/1/image/dmlkZW9faWNvbi5wbmc=/dissolve/100/gravity/Center/dx/0/dy/0/ws/0.54.jpg";
        eq("qiniu style wm tail stripped", UrlSanitizer.sanitize(wm), base);
        String resize = base + "-s3-cC-q:200:200:200:200:q75.jpg";
        eq("resize style kept", UrlSanitizer.sanitize(resize), resize);
        String fop = base + "?imageMogr2/thumbnail/200x200/watermark/1/image/xxx";
        eq("fop query stripped", UrlSanitizer.sanitize(fop), base);
        String auth = base + "?e=123456&token=abcd";
        eq("auth query kept", UrlSanitizer.sanitize(auth), auth);
        eq("fragment kept", UrlSanitizer.sanitize(base + "#frag"), base + "#frag");
        eq("fragment + wm", UrlSanitizer.sanitize(wm + "#frag"), base + "#frag");
        eq("idempotent", UrlSanitizer.sanitize(UrlSanitizer.sanitize(wm)), base);
        String v = "https://cdn.meipian.cn/v/1.mp4" + "-s3-cC-q-wm:400:400:0:0:q75:watermark/1/image/eA==/dissolve/100/gravity/SouthEast/ws/0.2.mp4";
        eq("video style wm stripped", UrlSanitizer.sanitize(v), "https://cdn.meipian.cn/v/1.mp4");
        eq("bang separator", UrlSanitizer.sanitize(base + "!wm:watermark/1/x.jpg"), base);
        eq("short wm token", UrlSanitizer.sanitize(base + "-wm:200:q75.jpg"), base);
        eq("null safe", UrlSanitizer.sanitize(null), null);
        eq("non-http untouched", UrlSanitizer.sanitize("file:///a.jpg-wm:1.jpg"), "file:///a.jpg-wm:1.jpg");
        System.out.println("pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}
