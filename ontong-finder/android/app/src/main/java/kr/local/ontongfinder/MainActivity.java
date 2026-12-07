package kr.local.ontongfinder;
import android.app.Activity;
import android.os.Bundle;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.net.Uri;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.widget.Toast;
import org.json.JSONObject;
public class MainActivity extends Activity {
    private static final String HOME = "file:///android_asset/index.html";
    private WebView web;
    private String pendingText;
    private boolean ready;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(0xff164d40);
        getWindow().setNavigationBarColor(0xff164d40);
        web = new WebView(this);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setSupportMultipleWindows(false);
        settings.setBlockNetworkLoads(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) { return handle(req.getUrl()); }
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) { return handle(Uri.parse(url)); }
            @Override public void onPageFinished(WebView v,String url) { if (HOME.equals(url)) {ready=true; flushShare();} }
        });
        setContentView(web);
        acceptShare(getIntent());
        web.loadUrl(HOME);
    }
    private boolean handle(Uri uri) {
        if (HOME.equals(uri.toString())) return false;
        String host=uri.getHost();
        if ("https".equals(uri.getScheme()) && ("map.naver.com".equals(host)||"map.kakao.com".equals(host)||"www.google.com".equals(host))) {
            try { startActivity(new Intent(Intent.ACTION_VIEW,uri)); }
            catch (ActivityNotFoundException e) { Toast.makeText(this,"지도를 열 수 있는 앱이 없습니다.",Toast.LENGTH_SHORT).show(); }
        }
        return true;
    }
    private void acceptShare(Intent intent) {
        if(intent!=null && Intent.ACTION_SEND.equals(intent.getAction()) && "text/plain".equals(intent.getType())) {
            CharSequence t=intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if(t!=null) { pendingText=t.toString(); flushShare(); }
        }
    }
    private void flushShare() {
        if (ready && pendingText!=null) {
            String value=pendingText; pendingText=null;
            web.evaluateJavascript("window.applySharedText("+JSONObject.quote(value)+")",null);
        }
    }
    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); setIntent(intent); acceptShare(intent); }
    @Override protected void onDestroy() { if(web!=null) web.destroy(); super.onDestroy(); }
}
