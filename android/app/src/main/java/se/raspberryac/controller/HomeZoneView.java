package se.raspberryac.controller;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.MotionEvent;
import android.view.ViewGroup;
import java.util.function.BiConsumer;
import android.webkit.*;
import java.io.IOException;

/** Home-zone preview and draft coordinate picker. Only public raster tile indices are requested from the network. */
final class HomeZoneView extends WebView {
    private static final String PAGE = "https://appassets.androidplatform.net/home-zone.html";
    private static final String CREDIT = "https://www.openstreetmap.org/copyright";
    private HomeZone draft = new HomeZone(Double.NaN, Double.NaN, HomeZone.DEFAULT_RADIUS);
    private boolean ready, disposed;
    private String pendingArea;

    HomeZoneView(Context context, BiConsumer<Double,Double> pick) {
        super(context);
        setBackground(Ui.shape(context,Ui.PAPER,12));
        setClipToOutline(true);
        setHorizontalScrollBarEnabled(false);
        setVerticalScrollBarEnabled(false);
        WebSettings settings = getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setGeolocationEnabled(false);
        settings.setJavaScriptEnabled(true);
        settings.setUserAgentString(settings.getUserAgentString()
            + " RaspberryAC-HomeMap (+https://github.com/LEC1224/raspberry-ac)");
        setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (PAGE.equals(uri.toString())) {
                    try {
                        return new WebResourceResponse("text/html","UTF-8",context.getAssets().open("home-zone.html"));
                    } catch (IOException error) { throw new IllegalStateException(error); }
                }
                if ("https".equals(uri.getScheme()) && "tile.openstreetmap.org".equals(uri.getHost())
                        && uri.getPath().matches("/[0-9]+/[0-9]+/[0-9]+\\.png")) return null;
                return new WebResourceResponse("text/plain","UTF-8",null);
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (disposed || !request.hasGesture() || !request.isForMainFrame()) return true;
                if ("https".equals(uri.getScheme()) && "appassets.androidplatform.net".equals(uri.getAuthority())
                        && "/select-home".equals(uri.getPath())) {
                    try {
                        double lat = Double.parseDouble(uri.getQueryParameter("lat"));
                        double lon = Double.parseDouble(uri.getQueryParameter("lon"));
                        if (Math.abs(lat) <= 90 && Math.abs(lon) <= 180) pick.accept(lat,lon);
                    } catch (NumberFormatException | NullPointerException ignored) { }
                } else if (CREDIT.equals(uri.toString())) {
                    try { context.startActivity(new Intent(Intent.ACTION_VIEW,request.getUrl())); }
                    catch (ActivityNotFoundException ignored) { }
                }
                return true;
            }

            @Override public void onPageFinished(WebView view,String url) {
                if (!disposed && PAGE.equals(url)) {
                    ready=true; render();
                    if (pendingArea != null) { evaluateJavascript(pendingArea,null); pendingArea=null; }
                }
            }
        });
        loadUrl(PAGE);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (getParent() != null) {
            int action = event.getActionMasked();
            getParent().requestDisallowInterceptTouchEvent(action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL);
        }
        return super.onTouchEvent(event);
    }

    void update(HomeZone zone) {
        draft = zone;
        pendingArea=null;
        if (ready) render();
    }

    void showSelection() {
        if (ready && draft.configured()) evaluateJavascript("finishPicking()",null);
    }

    void browseNear(double lat,double lon,float accuracy) {
        String command = "browseNear("+lat+","+lon+","+accuracy+")";
        if (ready) evaluateJavascript(command,null); else pendingArea=command;
    }

    private void render() {
        String center = draft.configured() ? draft.latitude+","+draft.longitude : "null,null";
        evaluateJavascript("showZone("+center+","+draft.radiusKm+")",null);
    }

    void dispose() {
        disposed=true; ready=false;
        stopLoading();
        if (getParent() instanceof ViewGroup) ((ViewGroup)getParent()).removeView(this);
        destroy();
    }
}
