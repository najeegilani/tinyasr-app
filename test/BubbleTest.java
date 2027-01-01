package io.github.najeegilani.voicetyping;

import static org.junit.Assert.*;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.InputMethod;
import android.app.Activity;
import android.content.Context;
import android.graphics.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.view.accessibility.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/**
 * The real service, bubble, engine and recognizer (built for this computer), with recordings as the microphone. The
 * other app's field sits behind Android's own remote input connection, on a thread of its own.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w411dp-h891dp-xxhdpi", shadows = BubbleTest.Active.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class BubbleTest {
    /** Whether the other app still has this field open; Android asks its input method manager, which a test has not. */
    @Implements(className = "android.view.inputmethod.RemoteInputConnectionImpl", isInAndroidSdk = false)
    public static class Active {
        static boolean active = true;
        @Implementation protected boolean isActive() { return active; }
    }

    static final String S = "/home/claude/work/speech/", OUT = "/home/claude/work/uitest/shots/";
    static final int KEYBOARD = 1750, TEXT = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE;
    BubbleService service;
    Field field;

    /** Plays the recording in real time, then silence; every dictation starts it again. */
    static void mic(String wav) throws Exception {
        final short[] pcm;
        if (wav == null) pcm = new short[0];
        else {
            byte[] w = Files.readAllBytes(Paths.get(S + wav));
            pcm = new short[(w.length - 44) / 2];
            ByteBuffer.wrap(w, 44, w.length - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm);
        }
        final Map<Object, ShadowAudioRecord.AudioRecordSource> sources = Collections.synchronizedMap(new IdentityHashMap<>());
        ShadowAudioRecord.setSourceProvider(r -> sources.computeIfAbsent(r, x -> new ShadowAudioRecord.AudioRecordSource() {
            int at;
            @Override public int readInShortArray(short[] out, int off, int n, boolean block) {
                try { Thread.sleep(n / 16); } catch (InterruptedException e) { return 0; }
                for (int i = 0; i < n; i++) out[off + i] = at < pcm.length ? pcm[at++] : 0;
                return n;
            }
        }));
    }

    /** Another app's text field. */
    static final class Field {
        final Editable text = new SpannableStringBuilder();
        final EditorInfo info = new EditorInfo();
        final Object remote;

        Field(Context c, String app, int type, String start) throws Exception {
            info.packageName = app;
            info.inputType = type;
            text.append(start);
            Selection.setSelection(text, start.length());
            HandlerThread t = new HandlerThread("other app");
            t.start();
            InputConnection ic = new BaseInputConnection(new View(c), true) {
                @Override public Editable getEditable() { return text; }
            };
            Object impl = ReflectionHelpers.callConstructor(Class.forName("android.view.inputmethod.RemoteInputConnectionImpl"),
                    ClassParameter.from(Looper.class, t.getLooper()), ClassParameter.from(InputConnection.class, ic),
                    ClassParameter.from(InputMethodManager.class, c.getSystemService(InputMethodManager.class)), ClassParameter.from(View.class, null));
            Object binder = ReflectionHelpers.callInstanceMethod(impl, "asIRemoteAccessibilityInputConnection");
            Class<?> group = Class.forName("com.android.internal.inputmethod.CancellationGroup");
            remote = ReflectionHelpers.callConstructor(Class.forName("com.android.internal.inputmethod.RemoteAccessibilityInputConnection"),
                    ClassParameter.from((Class) Class.forName("com.android.internal.inputmethod.IRemoteAccessibilityInputConnection"), binder),
                    ClassParameter.from((Class) group, ReflectionHelpers.callConstructor(group)));
        }

        @Override public String toString() { return text.toString(); }
    }

    void focus(Field f) throws Exception {
        field = f;
        ReflectionHelpers.callInstanceMethod(InputMethod.class, service.getInputMethod(), "startInput",
                ClassParameter.from((Class) Class.forName("com.android.internal.inputmethod.RemoteAccessibilityInputConnection"), f.remote),
                ClassParameter.from(EditorInfo.class, f.info));
    }

    void start(String app, int type, String text) throws Exception {
        service = Robolectric.buildService(BubbleService.class).create().get();
        ReflectionHelpers.setField(AccessibilityService.class, service, "mInputMethod", new InputMethod(service));
        service.onServiceConnected();
        focus(new Field(service, app, type, text));
    }

    void keyboard(int top) throws Exception {
        List<AccessibilityWindowInfo> l = new ArrayList<>();
        AccessibilityWindowInfo app = AccessibilityWindowInfo.obtain();
        Shadows.shadowOf(app).setType(AccessibilityWindowInfo.TYPE_APPLICATION);
        Shadows.shadowOf(app).setBoundsInScreen(new Rect(0, 0, 1233, 2673));
        l.add(app);
        if (top >= 0) {
            AccessibilityWindowInfo k = AccessibilityWindowInfo.obtain();
            Shadows.shadowOf(k).setType(AccessibilityWindowInfo.TYPE_INPUT_METHOD);
            Shadows.shadowOf(k).setBoundsInScreen(new Rect(0, top, 1233, 2673));
            l.add(k);
        }
        ((ShadowAccessibilityService) org.robolectric.shadow.api.Shadow.extract(service)).setWindows(l);
        service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED));
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(60));
    }

    @Before public void setUp() throws Exception {
        new File(OUT).mkdirs();
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO);
        mic("jfk.wav");
        Active.active = true;
        Updater.base = "http://127.0.0.1:1/";
    }

    @After public void tearDown() { if (service != null) service.onDestroy(); }

    List<View> overlays() {
        return ((ShadowWindowManagerImpl) org.robolectric.shadow.api.Shadow.extract(service.getSystemService(WindowManager.class))).getViews();
    }
    Bubble bubble() { return ReflectionHelpers.getField(service, "bubble"); }
    <T> T of(String name) { return ReflectionHelpers.getField(bubble(), name); }
    boolean visible() { return overlays().contains((View) of("pill")); }
    String caption() { return overlays().contains((View) of("caption")) ? ((TextView) of("caption")).getText().toString() : null; }
    boolean recording() { return of("recording") != null; }
    boolean idle() { return of("recording") == null && of("finishing") == null; }

    float px, py;
    void touch(int action, float x, float y) {
        px = x; py = y;
        long t = SystemClock.uptimeMillis();
        MotionEvent e = MotionEvent.obtain(t, t, action, x, y, 0);
        ((View) of("mic")).dispatchTouchEvent(e);
    }
    void press() { touch(MotionEvent.ACTION_DOWN, 1100, 1400); }
    void release() { touch(MotionEvent.ACTION_UP, px, py); }
    /** Lets the clock pass the point where a press becomes a hold. */
    void hold() { Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(Bubble.HOLD_MS + 10)); }

    interface Until { boolean ok(); }
    void run(long max, Until u) throws Exception {
        long t = System.currentTimeMillis();
        while (!u.ok()) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            if (System.currentTimeMillis() - t > max) fail("timeout; field: " + field + " caption: " + caption());
            Thread.sleep(5);
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    void forMs(long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        run(ms + 3000, () -> System.currentTimeMillis() >= end);
    }

    @Test public void appearsWithTheKeyboardOnly() throws Exception {
        start("com.whatsapp", TEXT, "");
        keyboard(-1); assertFalse(visible());
        keyboard(KEYBOARD); assertTrue(visible());
        WindowManager.LayoutParams at = of("pillAt");
        assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, at.type);
        assertTrue("over the keyboard and the message box", at.y + 52 * 3 <= KEYBOARD - 70 * 3 && at.x + 102 * 3 <= 1233);
        keyboard(2600); assertFalse("a thin strip is no keyboard", visible());
        keyboard(KEYBOARD); assertTrue(visible());
        focus(new Field(service, "com.bank", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, ""));
        keyboard(KEYBOARD); assertFalse("hidden for passwords", visible());
        focus(new Field(service, "com.whatsapp", TEXT, ""));
        keyboard(KEYBOARD); assertTrue(visible());
        new Prefs(service).bubble(false);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(60));
        assertFalse("switched off", visible());
        new Prefs(service).bubble(true);
    }

    @Test public void holdToTalk() throws Exception {
        start("com.whatsapp", TEXT, "Quote:");
        keyboard(KEYBOARD);
        press(); hold();
        run(20000, () -> caption() != null && caption().contains("fellow Am"));
        assertTrue(recording());
        shot("hold_en");
        run(40000, () -> field.toString().endsWith("do for you.") && caption().contains("Ask what you can do for your country."));
        release();
        assertFalse(recording());
        run(20000, this::idle);
        forMs(200);
        assertEquals("Quote: And so my fellow Americans. Ask not what your country can do for you. Ask what you can do for your country.", field.toString());
        assertNull(caption());
        assertTrue(visible());
    }

    @Test public void handsFreeUrdu() throws Exception {
        mic("prus/21100197/21100197_200.wav");
        start("com.anthropic.claude", TEXT, "");
        keyboard(KEYBOARD);
        ((View) of("chip")).performClick();
        assertEquals(Lang.UR, new Prefs(service).lang());
        shot("idle_ur");
        press(); release();
        assertTrue("keeps listening after the tap", recording());
        run(30000, () -> caption() != null && caption().contains("بدل") || field.toString().contains("بدل"));
        assertTrue(recording());
        press(); release();
        assertFalse(recording());
        run(20000, this::idle);
        forMs(200);
        assertEquals("سوئیوں کی جڑواں ٹھیس کا جھگڑا لفظوں کی جھڑپ میں بدل گیا۔", field.toString());
    }

    @Test public void romanSpelling() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        Roman r = new Roman();
        for (String l : new String[] {"learned", "common"}) r.add(c.getAssets().open("roman/" + l + ".txt"));
        String[][] all = {
                {"आप कैसे हैं?", "aap kaise hain?"},
                {"मैं ठीक हूँ। शुक्रिया", "main theek hoon. shukriya"},
                {"मुझे कल office जाना है, इसलिए जल्दी सोना पड़ेगा.", "mujhe kal office jana hai, is liye jaldi sona parega."},
                {"उन्होंने मेरे सवालों के जवाब नहीं दिए", "unhone mere sawalon ke jawab nahi diye"},
                {"ज़रूरत जरूरत ज़रूरत", "zaroorat zaroorat zaroorat"}, // both ways to write a dot, and none
                {"शहरों में बातें करूंगा, जाऊँगी", "shehron mein baatein karunga, jaungi"},
                {"मतलब पढ़ना लड़की कहना महसूस ज़मीन", "matlab parhna larki kehna mehsoos zameen"},
                {"स्विमिंग कंपनी मोबाइल", "swimming company mobile"},
                {"१२३ 45 WhatsApp پر", "123 45 WhatsApp پر"},
                {"", ""}, {"्", ""}, {"ं", ""}, {"़ा", ""}, {"क", "k"}, {"अ", "a"},
        };
        for (String[] a : all) if (!a[0].equals("क")) assertEquals(a[0], a[1], r.of(a[0]));
        Random random = new Random(1); // any order of letters and signs gives something, and only Roman letters
        for (int i = 0; i < 20000; i++) {
            StringBuilder b = new StringBuilder();
            for (int n = random.nextInt(9); n >= 0; n--) b.append((char) (0x900 + random.nextInt(0x80)));
            assertTrue(b.toString(), r.of(b.toString()).matches("[ -~॰]*"));
        }
    }

    @Test public void handsFreeRoman() throws Exception {
        mic("prus/21100197/21100197_200.wav");
        start("com.whatsapp", TEXT, "Ali:");
        keyboard(KEYBOARD);
        View chip = of("chip");
        chip.performClick();
        chip.performClick();
        assertEquals(Lang.ROMAN, new Prefs(service).lang());
        assertEquals("Roman", ((TextView) chip).getText().toString());
        press(); release();
        run(30000, () -> caption() != null && caption().contains("jhagra"));
        shot("free_roman");
        run(30000, () -> caption() != null && caption().contains("badal") || field.toString().contains("badal"));
        press(); release();
        run(20000, this::idle);
        forMs(200);
        assertEquals("Ali: suiyon ki jurwa thes ka jhagra labjon ki jharap mein badal gaya.", field.toString());
        chip.performClick();
        assertEquals(Lang.EN, new Prefs(service).lang());
    }

    @Test public void urduCaption() throws Exception {
        mic("prus/21100197/21100197_200.wav");
        start("com.whatsapp", TEXT, "");
        keyboard(KEYBOARD);
        ((View) of("chip")).performClick();
        press(); release();
        run(30000, () -> caption() != null && caption().contains("جھگڑا"));
        shot("free_ur");
    }

    @Test public void silenceEndsHandsFree() throws Exception {
        mic(null);
        start("com.whatsapp", TEXT, "a");
        keyboard(KEYBOARD);
        press(); release();
        run(25000, this::idle);
        assertEquals("a", field.toString());
        assertNull(caption());
    }

    @Test public void draggingMovesAndRemembers() throws Exception {
        start("com.whatsapp", TEXT, "");
        keyboard(KEYBOARD);
        WindowManager.LayoutParams at = of("pillAt");
        int x = at.x, y = at.y;
        press();
        touch(MotionEvent.ACTION_MOVE, px - 400, py - 300);
        assertFalse("a drag does not listen", recording());
        release();
        assertEquals(x - 400, at.x);
        assertEquals(y - 300, at.y);
        assertTrue(idle());
        keyboard(-1);
        keyboard(KEYBOARD);
        assertEquals(x - 400, at.x, 2);
        assertEquals(y - 300, at.y, 2);
        keyboard(KEYBOARD - 100); // a taller keyboard takes it along
        assertEquals(y - 400, at.y, 2);
        press();
        touch(MotionEvent.ACTION_MOVE, px, py + 2000);
        release();
        assertTrue("never under the keyboard", at.y + 52 * 3 <= KEYBOARD - 100);
        forMs(500);
        assertEquals("", field.toString());
    }

    @Test public void movingWhileHoldingKeepsListening() throws Exception {
        start("com.whatsapp", TEXT, "");
        keyboard(KEYBOARD);
        press(); hold();
        touch(MotionEvent.ACTION_MOVE, px - 60, py - 60);
        assertTrue(recording());
        run(20000, () -> caption().contains("fellow"));
        release();
        run(20000, this::idle);
        forMs(200);
        assertTrue(field.toString(), field.toString().startsWith("And so my fellow"));
    }

    @Test public void closingTheKeyboardWritesTheRest() throws Exception {
        start("com.whatsapp", TEXT, "");
        keyboard(KEYBOARD);
        press(); release();
        run(20000, () -> caption().contains("fellow"));
        keyboard(-1);
        assertFalse(visible());
        assertNull(caption());
        assertFalse(recording());
        run(20000, this::idle);
        forMs(200);
        assertTrue(field.toString(), field.toString().startsWith("And so my fellow"));
    }

    @Test public void neverWritesIntoAnotherApp() throws Exception {
        start("com.whatsapp", TEXT, "");
        keyboard(KEYBOARD);
        press(); release();
        run(20000, () -> caption().contains("fellow"));
        Field chat = field;
        focus(new Field(service, "com.android.chrome", TEXT, ""));
        press(); release();
        run(20000, this::idle);
        forMs(300);
        assertEquals("", field.toString());
        assertEquals("", chat.toString());
        assertEquals(service.getString(R.string.no_field), caption());
    }

    @Test public void twoHoldsInARow() throws Exception {
        start("com.whatsapp", TEXT, "");
        keyboard(KEYBOARD);
        press(); hold();
        run(20000, () -> caption().contains("fellow"));
        release();
        press(); hold(); // at once, while the first is finishing
        run(20000, () -> field.toString().contains("fellow") && caption().contains("fellow"));
        release();
        run(20000, this::idle);
        forMs(200);
        assertTrue(field.toString(), field.toString().matches("And so my fellow.*And so my fellow.*"));
    }

    @Test public void switchingLanguageWhileHandsFree() throws Exception {
        start("com.whatsapp", TEXT, "");
        keyboard(KEYBOARD);
        press(); release();
        run(20000, () -> caption().contains("fellow"));
        ((View) of("chip")).performClick();
        assertTrue(recording());
        assertEquals("اردو", ((TextView) of("chip")).getText().toString());
        run(20000, () -> field.toString().startsWith("And so my fellow"));
        press(); release();
        run(20000, this::idle);
    }

    /** Before Android 13, or in a field without an input connection: the text is set on the field itself. */
    @Test public void olderAndroid() throws Exception {
        start("com.whatsapp", TEXT, "");
        Activity a = Robolectric.buildActivity(Activity.class).setup().get();
        EditText e = new EditText(a);
        a.setContentView(e);
        e.setText("Hi (old) end");
        e.setSelection(4, 7);
        Target t = new Target(service) {
            @Override AccessibilityNodeInfo focused() {
                AccessibilityNodeInfo n = e.createAccessibilityNodeInfo();
                Shadows.shadowOf(n).setOnPerformActionListener((action, args) -> e.performAccessibilityAction(action, args));
                return n;
            }
        };
        Active.active = false;
        assertTrue(t.write("one two."));
        assertEquals("Hi (one two.) end", e.getText().toString());
        assertEquals(12, e.getSelectionEnd());
        e.setText("Hello.");
        e.setSelection(6);
        assertTrue(t.write("How are you?"));
        assertEquals("Hello. How are you?", e.getText().toString());
        e.setText("");
        e.setHint("Message");
        assertTrue(t.write("Hi"));
        assertEquals("Hi", e.getText().toString());
        ReflectionHelpers.setField(InputMethod.class, service.getInputMethod(), "mInputStarted", false);
        assertTrue(t.write("there"));
        assertEquals("Hi there", e.getText().toString());
        assertFalse(t.password());
    }

    @Test public void microphoneTrouble() throws Exception {
        ShadowAudioRecord.setSourceProvider(r -> new ShadowAudioRecord.AudioRecordSource() {
            @Override public int readInShortArray(short[] out, int off, int n, boolean block) { return -3; }
        });
        start("com.whatsapp", TEXT, "x");
        keyboard(KEYBOARD);
        press(); release();
        run(20000, this::idle);
        assertEquals("x", field.toString());
        assertEquals(service.getString(R.string.error_mic), caption());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5));
        assertNull(caption());
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO);
        press(); release();
        assertFalse(recording());
        assertEquals(MainActivity.class.getName(), Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedActivity().getComponent().getClassName());
    }

    /** Serves what the "download" branch would, and counts what is asked for. */
    com.sun.net.httpserver.HttpServer server;
    final List<String> asked = Collections.synchronizedList(new ArrayList<>());
    void github(int code, byte[] apk, String sha) throws Exception {
        asked.clear();
        server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        byte[] json = ("{\"versionCode\": " + code + ", \"versionName\": \"9.9\", \"size\": " + apk.length + ", \"sha256\": \"" + sha + "\"}").getBytes("UTF-8");
        server.createContext("/", x -> {
            asked.add(x.getRequestURI().getPath());
            byte[] b = x.getRequestURI().getPath().endsWith("json") ? json : apk;
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        Updater.base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        Updater.state = Updater.State.IDLE;
        Updater.screenOpen = Updater.bubbleOpen = false;
        ReflectionHelpers.setStaticField(Updater.class, "deferred", false);
    }
    static String sha(byte[] b) throws Exception { return String.format("%064x", new java.math.BigInteger(1, java.security.MessageDigest.getInstance("SHA-256").digest(b))); }
    void look(boolean byHand) throws Exception {
        boolean[] done = {false};
        Updater.run(RuntimeEnvironment.getApplication(), byHand, () -> done[0] = true);
        run(10000, () -> done[0]);
    }
    void allowInstalls(boolean on) { Shadows.shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).setCanRequestPackageInstalls(on); }
    void metered(boolean on) { Shadows.shadowOf(RuntimeEnvironment.getApplication().getSystemService(android.net.ConnectivityManager.class)).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(android.net.NetworkInfo.DetailedState.CONNECTED, on ? 0 : 1, 0, true, true)); }
    int sessions() { return RuntimeEnvironment.getApplication().getPackageManager().getPackageInstaller().getMySessions().size(); }

    @Test public void updates() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        byte[] apk = new byte[300000];
        new Random(1).nextBytes(apk);
        allowInstalls(true); metered(false);
        github((int) Updater.installed(c), apk, sha(apk));
        look(false);
        assertEquals(Updater.State.CURRENT, Updater.state);
        assertEquals(Arrays.asList("/update.json"), asked);

        github(99, apk, sha(apk));
        metered(true); look(false);
        assertEquals("mobile data: only says so", Updater.State.AVAILABLE, Updater.state);
        assertEquals(1, asked.size());
        metered(false); Updater.bubbleOpen = true; look(false);
        assertEquals("not while the bubble is open", Updater.State.AVAILABLE, Updater.state);
        assertEquals(0, sessions());
        assertEquals("9.9", Updater.version);
        Updater.bubbleOpen = false;
        Updater.closed(c);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(11));
        run(10000, () -> Updater.state == Updater.State.INSTALLING);
        run(10000, () -> sessions() == 1);
        assertEquals("downloaded once", 1, Collections.frequency(asked, "/VoiceTyping.apk"));
        android.content.pm.PackageInstaller.SessionInfo s = c.getPackageManager().getPackageInstaller().getMySessions().get(0);
        assertEquals(c.getPackageName(), s.getAppPackageName());
    }

    @Test public void badOrForbiddenUpdates() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        byte[] apk = new byte[5000];
        allowInstalls(true); metered(false);
        github(99, apk, sha(new byte[1]));
        look(true);
        assertEquals("another file than announced", Updater.State.FAILED, Updater.state);
        assertEquals(0, sessions());
        assertFalse(new File(c.getCacheDir(), "VoiceTyping.apk").exists());
        github(99, apk, sha(apk));
        allowInstalls(false); look(true);
        assertEquals(Updater.State.AVAILABLE, Updater.state);
        assertEquals(0, sessions());
        server.stop(0);
        look(true);
        assertEquals(Updater.State.FAILED, Updater.state);
    }

    @Test public void updateJobAndQuestions() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        github((int) Updater.installed(c), new byte[1], "");
        Updater.schedule(c);
        android.app.job.JobInfo j = c.getSystemService(android.app.job.JobScheduler.class).getPendingJob(1);
        assertTrue(j.isPeriodic() && j.isPersisted());
        assertEquals(3600000, j.getIntervalMillis());
        new Prefs(c).autoUpdate(false);
        Updater.schedule(c);
        assertNull(c.getSystemService(android.app.job.JobScheduler.class).getPendingJob(1));
        android.content.Intent ask = new android.content.Intent("confirm"), i = new android.content.Intent(UpdateReceiver.STATUS)
                .putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION).putExtra(android.content.Intent.EXTRA_INTENT, ask);
        new UpdateReceiver().onReceive(c, i);
        assertNull("no dialog out of the blue", Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedActivity());
        assertEquals(1, Shadows.shadowOf(c.getSystemService(android.app.NotificationManager.class)).size());
        Updater.screenOpen = true;
        new UpdateReceiver().onReceive(c, i);
        assertEquals("confirm", Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedActivity().getAction());
    }

    /** The real files on GitHub, when run with the network. */
    @Test public void live() throws Exception {
        Updater.state = Updater.State.IDLE;
        Updater.base = "https://raw.githubusercontent.com/najeegilani/tinyasr-app/download/";
        allowInstalls(true); metered(false);
        Shadows.shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).getInternalMutablePackageInfo(RuntimeEnvironment.getApplication().getPackageName()).versionCode = 0;
        boolean[] done = {false};
        Updater.run(RuntimeEnvironment.getApplication(), true, () -> done[0] = true);
        run(90000, () -> done[0]);
        // reached only with the announced file, after its checksum was compared
        assertTrue(new File(RuntimeEnvironment.getApplication().getCacheDir(), "VoiceTyping.apk").exists());
        System.out.println("live version " + Updater.version + ", sessions " + sessions() + ", bytes " + new File(RuntimeEnvironment.getApplication().getCacheDir(), "VoiceTyping.apk").length());
    }

    /** The user types: the field changes and says so. */
    void type(String text) throws Exception {
        field.text.replace(0, field.text.length(), text);
        Selection.setSelection(field.text, text.length());
        service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED));
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(80));
    }

    String dictate() throws Exception {
        press(); hold();
        forMs(6000);
        release();
        run(20000, this::idle);
        forMs(500);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400));
        return field.toString();
    }

    @Test public void learnsFromCorrections() throws Exception {
        start("com.whatsapp", TEXT, "");
        keyboard(KEYBOARD);
        String heard = dictate();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)gro\\S*( (bot|pot|but|bought))?").matcher(heard);
        assertTrue(heard, m.find());
        String wrong = m.group().replaceAll("\\p{Punct}+$", "");
        System.out.println("dictated: " + heard);
        type(heard.replace(wrong, "Groqbot"));
        type(""); // sent
        String saved = new Prefs(service).words();
        System.out.println("saved: " + saved);
        assertEquals(wrong + "\tGroqbot\t1\n", saved);
        assertTrue(caption(), caption().contains("Learned: " + wrong + " → Groqbot"));
        shot("learned");

        String again = dictate();
        System.out.println("again: " + again);
        assertTrue(again, again.contains("Groqbot") && !again.contains(wrong));
        // tapping the note takes the word back
        type(again.replace("report", "reports"));
        keyboard(-1);
        assertEquals("a second correction", 2, new Prefs(service).words().split("\n").length);
        new Prefs(service).words("");
    }

    @Test public void undoTakesBack() throws Exception {
        start("com.whatsapp", TEXT, "");
        keyboard(KEYBOARD);
        String heard = dictate();
        System.out.println("dictated: " + heard);
        type(heard.replace("report", "rapport"));
        System.out.println("field now: " + field);
        type("");
        System.out.println("saved: " + new Prefs(service).words() + " caption: " + caption());
        ((View) of("caption")).performClick();
        assertEquals("", new Prefs(service).words());
        assertEquals("Forgotten.", caption());
    }

    @Test public void learningSwitchedOff() throws Exception {
        start("com.whatsapp", TEXT, "");
        new Prefs(service).learn(false);
        keyboard(KEYBOARD);
        String heard = dictate();
        type(heard.replace("report", "rapport"));
        keyboard(-1);
        assertEquals("", new Prefs(service).words());
    }

    @Test public void wordsScreen() throws Exception {
        new Prefs(RuntimeEnvironment.getApplication()).words("grog pot\tGrokbot\t1\nthere\ttheir\t0\n");
        setup("words");
    }

    @Test public void setupScreen() throws Exception { setup("setup"); }
    @Test @Config(sdk = 34, qualifiers = "w411dp-h891dp-night-xxhdpi") public void night() throws Exception {
        setup("setup_night");
        start("com.whatsapp", TEXT, "");
        keyboard(KEYBOARD);
        press(); release();
        run(20000, () -> caption().contains("fellow"));
        shot("free_night");
    }

    void setup(String name) throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        long end = System.currentTimeMillis() + 20000;
        TextView st = ReflectionHelpers.getField(a, "status");
        while (!st.getText().toString().contains("ready")) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(st.getText().toString(), System.currentTimeMillis() < end);
            Thread.sleep(20);
        }
        ViewGroup page = (ViewGroup) ((ViewGroup) ((ViewGroup) a.findViewById(android.R.id.content)).getChildAt(0)).getChildAt(0);
        page.measure(View.MeasureSpec.makeMeasureSpec(1233, View.MeasureSpec.EXACTLY), 0);
        page.layout(0, 0, 1233, page.getMeasuredHeight());
        Bitmap b = Bitmap.createBitmap(1233, page.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(a.getColor(R.color.panel));
        page.draw(c);
        save(b, name);
    }

    /** The overlays where they sit over the keyboard's edge; the keyboard itself is only marked. */
    void shot(String name) throws Exception {
        int from = 1150, to = 1900;
        Bitmap b = Bitmap.createBitmap(1233, to - from, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(service.getColor(R.color.panel));
        Paint p = new Paint();
        p.setColor(service.getColor(R.color.key_down));
        c.drawRect(0, KEYBOARD - from, 1233, to - from, p);
        for (String w : new String[] {"pill", "caption"}) {
            View v = of(w);
            if (!overlays().contains(v)) continue;
            WindowManager.LayoutParams at = of(w + "At");
            v.measure(View.MeasureSpec.makeMeasureSpec(1233 - 48, View.MeasureSpec.AT_MOST), 0);
            v.layout(0, 0, v.getMeasuredWidth(), v.getMeasuredHeight());
            c.save();
            c.translate(at.x, at.y - from);
            v.draw(c);
            c.restore();
        }
        save(b, name);
    }

    static void save(Bitmap b, String name) throws Exception {
        try (OutputStream o = new FileOutputStream(OUT + name + ".png")) { b.compress(Bitmap.CompressFormat.PNG, 100, o); }
    }
}
