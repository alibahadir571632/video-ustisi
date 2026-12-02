package io.vidstudio.app;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.WindowManager;
import android.webkit.*;
import android.widget.Toast;
import androidx.webkit.WebViewAssetLoader;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {
    private WebView web;
    private ValueCallback<Uri[]> chooser;
    private PermissionRequest pendingPerm;
    private OutputStream dl;
    private String dlName;
    private File dlTemp;
    private static final int REQ_FILE = 11, REQ_MIC = 12;

    /** Bridge: the page hands finished files here in small base64 pieces. */
    class Bridge {
        @JavascriptInterface public void begin(String name) {
            try { end(false); dlName = name; dlTemp = File.createTempFile("dl", ".tmp", getCacheDir()); dl = new FileOutputStream(dlTemp); }
            catch (Exception e) { dl = null; }
        }
        @JavascriptInterface public void chunk(String b64) {
            try { if (dl != null) dl.write(Base64.decode(b64, Base64.DEFAULT)); } catch (Exception e) { dl = null; }
        }
        @JavascriptInterface public void finish() { end(true); }
        @JavascriptInterface public void fail() { end(false); }
    }

    private void end(boolean save) {
        try { if (dl != null) dl.close(); } catch (Exception ignored) {}
        boolean had = dl != null; dl = null;
        if (save && had && dlTemp != null) {
            final String name = dlName; final File tmp = dlTemp;
            new Thread(() -> {
                String where = store(name, tmp);
                runOnUiThread(() -> Toast.makeText(this, where != null ? ("✓ Downloads/" + name) : "Kaydedilemedi", Toast.LENGTH_LONG).show());
                tmp.delete();
            }).start();
        } else if (dlTemp != null) dlTemp.delete();
    }

    private String store(String name, File src) {
        try {
            String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase() : "";
            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (mime == null) mime = "application/octet-stream";
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                v.put(MediaStore.Downloads.MIME_TYPE, mime);
                v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                try (OutputStream o = getContentResolver().openOutputStream(u); java.io.InputStream i = new java.io.FileInputStream(src)) { copy(i, o); }
            } else {
                File d = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS); d.mkdirs();
                try (OutputStream o = new FileOutputStream(new File(d, name)); java.io.InputStream i = new java.io.FileInputStream(src)) { copy(i, o); }
            }
            return name;
        } catch (Exception e) { return null; }
    }
    private static void copy(java.io.InputStream i, OutputStream o) throws java.io.IOException { byte[] b = new byte[65536]; int n; while ((n = i.read(b)) > 0) o.write(b, 0, n); }

    /** Replaces "download a blob" in the page with a call to the bridge. */
    private static final String HOOK =
        "(function(){if(window.__hook)return;window.__hook=1;" +
        "const old=HTMLAnchorElement.prototype.click;" +
        "HTMLAnchorElement.prototype.click=function(){const a=this;if(a.download&&a.href.startsWith('blob:')){(async()=>{try{" +
        "const b=await (await fetch(a.href)).blob();AndroidDL.begin(a.download);const S=3*1024*1024;" +
        "for(let o=0;o<b.size;o+=S){const u=new Uint8Array(await b.slice(o,o+S).arrayBuffer());let s='';for(let i=0;i<u.length;i+=32768)s+=String.fromCharCode.apply(null,u.subarray(i,i+32768));AndroidDL.chunk(btoa(s))}" +
        "AndroidDL.finish()}catch(e){AndroidDL.fail()}})();return}return old.call(a)};})();";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        web = new WebView(this);
        setContentView(web);
        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this)).build();
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true); s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false); s.setAllowContentAccess(true);
        web.addJavascriptInterface(new Bridge(), "AndroidDL");
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) { return loader.shouldInterceptRequest(r.getUrl()); }
            @Override public void onPageStarted(WebView v, String url, android.graphics.Bitmap f) { v.evaluateJavascript(HOOK, null); }
            @Override public void onPageFinished(WebView v, String url) { v.evaluateJavascript(HOOK, null); }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("appassets.androidplatform.net".equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) {}
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (chooser != null) chooser.onReceiveValue(null);
                chooser = cb;
                try { startActivityForResult(p.createIntent(), REQ_FILE); } catch (Exception e) { chooser = null; return false; }
                return true;
            }
            @Override public void onPermissionRequest(PermissionRequest req) {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { req.grant(req.getResources()); return; }
                pendingPerm = req; requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            }
        });
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html");
    }

    @Override public void onRequestPermissionsResult(int c, String[] p, int[] g) {
        if (c == REQ_MIC && pendingPerm != null) {
            if (g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED) pendingPerm.grant(pendingPerm.getResources()); else pendingPerm.deny();
            pendingPerm = null;
        }
    }

    @Override protected void onActivityResult(int c, int r, Intent d) {
        if (c == REQ_FILE && chooser != null) { chooser.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r, d)); chooser = null; }
    }

    /** Back button: go to the app's home screen first, leave the app only from there. */
    @Override public void onBackPressed() {
        web.evaluateJavascript("(function(){const h=document.getElementById('home');if(h&&!h.hidden)return 'exit';const b=document.getElementById('gohome');if(b&&b.offsetParent){b.click();return 'ok'}return 'exit'})()", v -> {
            if (v != null && v.contains("exit")) finish();
        });
    }
}
