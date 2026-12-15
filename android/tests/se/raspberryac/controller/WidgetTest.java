package se.raspberryac.controller;

import android.app.*;
import android.appwidget.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.HttpURLConnection;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.json.*;
import se.raspberryac.controller.WidgetModel.Key;

/** Run only on a fresh emulator. HTTP is simulated in the connected scenarios. */
public final class WidgetTest extends Instrumentation {
    private int checks;
    private Context context;
    private SharedPreferences prefs;
    private AppWidgetHost host;
    private AppWidgetManager manager;
    private static final String INSTANCE = "offline-widget-test";
    private final int[] ids = new int[7];
    private final Class<?>[] types = { AcWidgets.Panel.class, AcWidgets.Remote.class,
        AcWidgets.Room.class, AcWidgets.Action.class, AcWidgets.Action.class,
        AcWidgets.Action.class, AcWidgets.Action.class };
    private final Key[] keys = {Key.HOME, Key.AWAY, Key.OFF, Key.UP};
    private final AppWidgetHostView[] views = new AppWidgetHostView[7];

    private boolean transport;
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        transport = args != null && "true".equals(args.getString("transport"));
        start();
    }
    private void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }
    private JSONObject sample() throws Exception {
        long now = System.currentTimeMillis() / 1000;
        JSONObject row = new JSONObject().put("start", now-300).put("end", now+600).put("price", .82);
        JSONObject plan = new JSONObject().put("intervals", new JSONArray().put(row))
            .put("windows", new JSONArray().put(new JSONObject().put("start", now+3600)));
        return new JSONObject().put("sent",true)
            .put("state",new JSONObject("{power:true,mode:'heat',temp:24,fan:'4',boost:'normal'}"))
            .put("energy",new JSONObject("{status:{armed:true,paused:false},config:{enabled:true},"+
                "room:{fresh:true,temperature_c:21.5,humidity_percent:46}}").put("plans",new JSONArray().put(plan)));
    }
    private WidgetModel read(JSONObject fixture) throws Exception {
        return new WidgetModel(fixture.getJSONObject("state"),fixture.getJSONObject("energy"),System.currentTimeMillis());
    }
    private void blocked(WidgetModel m, Key key, String choice) throws Exception {
        try {
            m.command(key,choice);
            throw new AssertionError("Should reject "+key);
        } catch (WidgetModel.Blocked expected) { checks++; }
    }
    private void actions() throws Exception {
        JSONObject fixture = sample(), state = fixture.getJSONObject("state"), energy = fixture.getJSONObject("energy");
        WidgetModel first = read(fixture);
        check(first.known && first.armed && first.enabled && first.power, "live snapshot");
        check(first.humidity.equals("46%") && first.room.endsWith("5°"), "sensor units");
        check(first.price.endsWith("82") && first.schedule.startsWith("Planned off"), "quarter price and plan");
        check(first.command(Key.ON,null).length()==2, "no extra value on power");
        check(first.command(Key.SWING,null).getString("value").equals("on"),"explicit swing");
        check(first.command(Key.STILL,null).getString("value").equals("off"),"explicit stop swing");
        check(first.command(Key.FAN,"quiet").getString("value").equals("quiet"), "quiet fan");
        check(first.command(Key.MODE,"cool").getString("value").equals("cool"), "cool");
        check(first.command(Key.ECO,null).getString("value").equals("on"), "ECO on");
        blocked(first, Key.MODE,"unknown"); blocked(first, Key.FAN,"6"); blocked(first,Key.NORMAL,null);
        blocked(first, Key.RESUME,null);
        state.put("temp",30); blocked(read(fixture), Key.UP,null);
        state.put("temp",17); blocked(read(fixture), Key.DOWN,null);
        state.put("mode","dry"); blocked(read(fixture), Key.FAN,"3"); blocked(read(fixture),Key.ECO,null);
        energy.getJSONObject("room").put("fresh",false);
        check(read(fixture).room.equals("—") && read(fixture).humidity.equals("—"), "suppress stale readings");
        energy.getJSONObject("config").put("enabled",false); blocked(read(fixture),Key.PAUSE,null);
        energy.getJSONObject("status").put("armed",false);
        for (Key key : Key.values()) if (key != Key.REFRESH) blocked(read(fixture),key,null);
        prefs.edit().putString("instance",INSTANCE).putInt("Hemma_temp",22).commit();
        PresenceProfiles profiles = new PresenceProfiles(context);
        ArrayList<JSONObject> posts = new ArrayList<>();
        AcClient.Exchange fake = (path, body) -> {
            JSONObject data = sample();
            if (body == null) {
                check(path.equals("/v1/state"), "fresh state first");
                data.getJSONObject("state").put("temp",20);
                return data;
            }
            posts.add(body);
            if (path.equals("/v1/energy/pause")) {
                data.getJSONObject("energy").getJSONObject("status").put("paused",body.getBoolean("paused"));
                return data.getJSONObject("energy");
            }
            check(path.equals("/v1/commands"), "paired command path");
            UUID.fromString(body.getString("request_id"));
            return data;
        };
        WidgetRun.execute(Key.REFRESH,null,INSTANCE,profiles,fake);
        check(posts.isEmpty(),"refresh cannot send");
        WidgetRun.execute(Key.UP,null,INSTANCE,profiles,fake);
        WidgetRun.execute(Key.DOWN,null,INSTANCE,profiles,fake);
        check(posts.get(0).getInt("value")==21 && posts.get(1).getInt("value")==19,"use freshly read setpoint");
        check(!posts.get(0).getString("request_id").equals(posts.get(1).getString("request_id")), "distinct IDs");
        WidgetRun.execute(Key.HOME,null,INSTANCE,profiles,fake);
        check(posts.get(2).getJSONObject("settings").getInt("temp")==22, "use edited Hemma profile");
        check(profiles.revision().equals(posts.get(2).getString("request_id")), "record confirmed selection");
        check(WidgetRun.execute(Key.PAUSE,null,INSTANCE,profiles,fake).paused, "pause response");
        check(posts.get(3).length()==1 && posts.get(3).getBoolean("paused"),"pause body");
        int[] writes={0};
        String revision = profiles.revision();
        try {
            WidgetRun.execute(Key.AWAY,null,INSTANCE,profiles,(path,body) -> {
                if (body!=null) { writes[0]++; throw new IOException("lost response"); }
                return sample();
            });
            throw new AssertionError("unconfirmed action succeeded");
        } catch (IOException expected) {
            check(writes[0]==1 && profiles.revision().equals(revision),"no retry or local selection on failure");
        }
    }

    private void bind() {
        manager = AppWidgetManager.getInstance(context);
        host = new AppWidgetHost(context, 13542);
        host.deleteHost();
        host.startListening();
        for (int i=0;i<ids.length;i++) {
            ids[i]=host.allocateAppWidgetId();
            ComponentName provider = new ComponentName(context,types[i]);
            check(manager.bindAppWidgetIdIfAllowed(ids[i],provider),"bind "+provider);
            AppWidgetProviderInfo info = manager.getAppWidgetInfo(ids[i]);
            check(info!=null && info.provider.equals(provider), "provider registered");
            if (i>=3) {
                check(info.configure.equals(new ComponentName(context,WidgetChoice.class)), "launcher configuration");
                AcWidgets.settings(context).edit().putString("key_"+ids[i],keys[i-3].name()).apply();
            }
            views[i]=host.createView(context,ids[i],info);
            views[i].setPadding(0,0,0,0);
        }
    }
    private int dp(int n) { return Ui.dp(context,n); }
    private void draw(Canvas canvas, View v, int x,int y,int width,int height) {
        v.measure(View.MeasureSpec.makeMeasureSpec(dp(width),View.MeasureSpec.EXACTLY),
                  View.MeasureSpec.makeMeasureSpec(dp(height),View.MeasureSpec.EXACTLY));
        v.layout(0,0,dp(width),dp(height));
        canvas.save(); canvas.translate(dp(x),dp(y)); v.draw(canvas); canvas.restore();
    }
    private void capture() throws Exception {
        for(int i=0;i<views.length;i++) {
            View content = views[i].findViewById(i<3 ? R.id.widget_root : R.id.action_key);
            check(content!=null, "RemoteViews inflation "+i);
            if(i>=3) check(((TextView)content.findViewById(R.id.action_name)).getText().toString().equals(keys[i-3].label),
                "per-instance action "+i);
        }
        check(((TextView)views[0].findViewById(R.id.target)).getText().toString().equals("24°C"),"populated panel");
        check(((TextView)views[2].findViewById(R.id.humidity)).getText().toString().contains("46%"),"monitor");
        Bitmap page = Bitmap.createBitmap(dp(394),dp(752),Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(page);
        GradientDrawable paper = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{0xffa4bbb9,0xffd5dfce,0xff809d98});
        paper.setBounds(0,0,page.getWidth(),page.getHeight()); paper.draw(canvas);
        draw(canvas,views[0],17,18,360,338);
        draw(canvas,views[1],17,370,360,172);
        draw(canvas,views[2],17,556,174,176);
        for (int i=0;i<4;i++) draw(canvas,views[3+i],203+(i%2)*93,556+(i/2)*94,81,82);
        save(page,"widgets.png");
        Bitmap small=Bitmap.createBitmap(dp(288),dp(520),Bitmap.Config.ARGB_8888);
        canvas=new Canvas(small); canvas.drawColor(0xffc7dad4);
        draw(canvas,views[0],10,5,244,238);
        draw(canvas,views[1],10,252,240,118);
        draw(canvas,views[2],10,380,114,112);
        draw(canvas,views[3],140,380,46,46);
        save(small,"small.png");
    }
    private void save(Bitmap image,String name) throws Exception {
        try(FileOutputStream file=new FileOutputStream(new File(context.getExternalFilesDir(null),name))) {
            image.compress(Bitmap.CompressFormat.PNG,100,file);
        }
        image.recycle();
    }
    private void choices() throws Exception {
        Intent pick = new Intent(context, WidgetChoice.class).setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
            .putExtra(AcWidgets.ID,ids[3]).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity activity = startActivitySync(pick);
        waitForIdleSync();
        check(!activity.isFinishing(),"launcher can configure a bound ID");
        runOnMainSync(()->{
            ArrayList<View> buttons = new ArrayList<>();
            activity.getWindow().getDecorView().findViewsWithText(buttons, "Turn on", View.FIND_VIEWS_WITH_TEXT);
            View on = null;
            for (View button : buttons)
                if (button instanceof Button && "Turn on".contentEquals(((Button)button).getText())) on = button;
            check(on != null && on.performClick(), "select new single action");
        });
        waitForIdleSync();
        check(AcWidgets.chosen(context,ids[3]) == Key.ON && AcWidgets.chosen(context,ids[4]) == Key.AWAY,
            "reconfiguration affects only the selected widget");
        check(!prefs.contains("widget_error") && !WidgetRun.busy(),"configuration does not transmit");
        for (Key key : new Key[]{Key.MODE,Key.FAN}) {
            Activity picker = startActivitySync(AcWidgets.intent(context, ids[0], WidgetChoice.Controls.class, key)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            waitForIdleSync();
            check(!picker.isFinishing(),"open " + key + " picker");
            getUiAutomation().performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
            SystemClock.sleep(450);
            check(!prefs.contains("widget_error") && !WidgetRun.busy(),"cancel without transmitting " + key);
        }
    }
    /** Exercise real discovery/session code with no HTTP sockets, including the write path. */
    private void transport(String test) throws Exception {
        prefs.edit().putString("instance",INSTANCE).putString("token","offline-fixture")
            .putString("remote_url","https://ac.invalid").commit();
        ArrayList<String> calls = new ArrayList<>();
        CountDownLatch returned = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AcClient client = new AcClient(context, null, (network,url) -> {
            if (!"ac.invalid".equals(url.getHost())) throw new IOException("No local fixture");
            String path = url.getPath();
            calls.add(path);
            boolean probe = path.equals("/v1/info");
            JSONObject reply = probe ? new JSONObject().put("platform","esp32").put("product","raspberry-ac")
                .put("api_version",1).put("instance_id", "wrong".equals(test) ? "other" : INSTANCE) : sample();
            return new HttpURLConnection(url) {
                final ByteArrayOutputStream body = new ByteArrayOutputStream();
                public void connect() {}
                public void disconnect() {}
                public boolean usingProxy() {return false;}
                public int getResponseCode() {return 200;}
                public OutputStream getOutputStream() {return body;}
                public InputStream getInputStream() throws IOException {
                    if (!Objects.equals(getRequestProperty("Authorization"),probe ? null : "Bearer offline-fixture"))
                        throw new IOException("Incorrect authorization boundary");
                    if (path.equals("/v1/commands") && !body.toString().contains("\"value\":25"))
                        throw new IOException("Wrong setpoint");
                    if ("replaced".equals(test) && path.equals("/v1/state"))
                        prefs.edit().putString("instance","different").commit();
                    return new ByteArrayInputStream(reply.toString().getBytes("UTF-8"));
                }
            };
        });
        try {
            runOnMainSync(() -> client.discoverOnce(exchange -> {
                try { WidgetRun.execute(Key.UP,null,INSTANCE,new PresenceProfiles(context),exchange); }
                catch (Throwable ex) {failure.set(ex);}
                finally {returned.countDown();}
            }));
            boolean complete = returned.await(4,TimeUnit.SECONDS);
            if ("wrong".equals(test)) {
                check(!complete && calls.equals(Arrays.asList("/v1/info")), "never send to another controller");
            } else if ("replaced".equals(test)) {
                check(complete && failure.get() instanceof CancellationException
                    && calls.equals(Arrays.asList("/v1/info","/v1/state")), "guard against re-pairing before write");
            } else {
                check(complete && failure.get()==null && calls.equals(Arrays.asList("/v1/info","/v1/state","/v1/commands")),
                    "verified route, fresh state and one command " + calls + " " + failure.get());
            }
        } finally { runOnMainSync(client::close); }
    }
    @Override public void onStart() {
        Bundle result=new Bundle();
        int outcome=Activity.RESULT_CANCELED;
        boolean isolated=false;
        try {
            context=getTargetContext();
            prefs=AcWidgets.controller(context);
            check(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk"),"emulator required");
            ConnectivityManager network = context.getSystemService(ConnectivityManager.class);
            // A newly started instrumentation process may not have its network yet.
            for (int i = 0; transport && network.getActiveNetwork() == null && i < 50; i++)
                SystemClock.sleep(100);
            check((network.getActiveNetwork()!=null)==transport,
                transport ? "connect emulator for mock transport" : "disconnect emulator first");
            check(prefs.getAll().isEmpty() && AcWidgets.settings(context).getAll().isEmpty(),"empty fixture app required");
            isolated=true;
            if (transport) {
                transport("valid");
                transport("wrong");
                transport("replaced");
                outcome=Activity.RESULT_OK;
                result.putString("stream",checks+" widget checks passed with simulated HTTP\n");
                return;
            }
            actions();
            runOnMainSync(this::bind);
            waitForIdleSync();
            SystemClock.sleep(600);
            JSONObject sample=sample();
            prefs.edit().putString("token","offline-fixture").putString("last_state",sample.getString("state"))
                .putString("last_energy",sample.getString("energy")).putLong("last_sync",System.currentTimeMillis()).commit();
            runOnMainSync(()->AcWidgets.redraw(context));
            waitForIdleSync(); SystemClock.sleep(950);
            runOnMainSync(()->{try { capture(); } catch(Exception e) {throw new RuntimeException(e);}});
            choices();
            runOnMainSync(()->views[0].findViewById(R.id.raise).performClick());
            waitForIdleSync(); SystemClock.sleep(850);
            check(prefs.contains("widget_error"), "offline action returns promptly");
            check(!WidgetRun.busy() && prefs.getString("last_state","").equals(sample.getString("state")),"no offline mutation");
            result.putString("stream",checks+" widget checks passed\n");
            outcome=Activity.RESULT_OK;
        } catch(Throwable error) {
            StringWriter failure=new StringWriter();
            error.printStackTrace(new PrintWriter(failure));
            result.putString("stream","FAILED "+failure+"\n");
        } finally {
            if(isolated) {
                if(host!=null) runOnMainSync(()->{host.stopListening();host.deleteHost();});
                prefs.edit().clear().commit();
                AcWidgets.settings(context).edit().clear().commit();
            }
            finish(outcome,result);
        }
    }
}
