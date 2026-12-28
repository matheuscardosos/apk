package com.autopaddle;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.WindowManager;

import java.nio.ByteBuffer;
import java.util.Locale;

/**
 * Captura a tela (reduzida), roda o motor a cada frame e manda o dedo virtual
 * para a posição prevista.
 */
public class CaptureService extends Service {

    public static volatile boolean running = false;
    public static final String EXTRA_CODE = "code", EXTRA_DATA = "data";
    private static final int CAP_W = 360;

    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;
    private Handler handler;

    private final Engine engine = new Engine();
    private int screenW, screenH, capW, capH;

    // controle
    private float offset = 0;           // dedo - raquete (se o jogo arrastar relativo)
    private float lastCmd = -1;
    private long cmdSince = 0, lastBallMs = 0;
    private int frames = 0; private long fpsT0 = 0; private float fps = 0;
    private double procMs = 0;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startAsForeground();
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        int code = intent.getIntExtra(EXTRA_CODE, 0);
        Intent data = intent.getParcelableExtra(EXTRA_DATA, Intent.class);
        if (projection != null || data == null) return START_NOT_STICKY;

        MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
        projection = mpm.getMediaProjection(code, data);
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }

        thread = new HandlerThread("autopaddle-capture");
        thread.start();
        handler = new Handler(thread.getLooper());

        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { handler.post(CaptureService.this::cleanup); stopSelf(); }
        }, handler);

        Rect b = getSystemService(WindowManager.class).getMaximumWindowMetrics().getBounds();
        screenW = b.width(); screenH = b.height();
        capW = Math.min(CAP_W, screenW);
        capH = Math.round(screenH * (capW / (float) screenW));

        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 3);
        reader.setOnImageAvailableListener(this::onImage, handler);
        int dpi = getResources().getDisplayMetrics().densityDpi;
        display = projection.createVirtualDisplay("autopaddle", capW, capH, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, handler);
        running = true;
        return START_NOT_STICKY;
    }

    private void onImage(ImageReader r) {
        Image img = r.acquireLatestImage();
        if (img == null) return;
        try {
            long t0 = SystemClock.elapsedRealtimeNanos();
            Image.Plane pl = img.getPlanes()[0];
            ByteBuffer buf = pl.getBuffer();
            Engine.Result res = engine.process(buf, img.getWidth(), img.getHeight(), pl.getRowStride(),
                    img.getTimestamp() / 1e9);
            procMs = procMs * 0.9 + 0.1 * (SystemClock.elapsedRealtimeNanos() - t0) / 1e6;
            control(res);
        } finally {
            img.close();
        }
    }

    private void control(Engine.Result res) {
        long now = SystemClock.uptimeMillis();
        frames++;
        if (now - fpsT0 >= 1000) { fps = frames * 1000f / (now - fpsT0); frames = 0; fpsT0 = now; }

        BotAccessibilityService bot = BotAccessibilityService.instance;
        if (bot == null) return;
        if (res.ballFound) lastBallMs = now;

        String st;
        if (!BotAccessibilityService.botOn) {
            st = String.format(Locale.US, "BOT OFF  %.0ffps", fps);
            if ((frames % 10) == 0) bot.setStatus(st);
            return;
        }
        float sx = screenW / (float) capW, sy = screenH / (float) capH;
        boolean lost = now - lastBallMs > 600;
        if (!res.playfieldOk || res.gameOver || lost || !res.paddleFound) {
            bot.release();
            offset = 0; lastCmd = -1; engine.reset();
            st = res.gameOver ? "FIM DE JOGO" : "procurando…";
            if ((frames % 5) == 0) bot.setStatus(st);
            return;
        }

        float padScreenX = res.padX * sx;
        float fingerY = (res.padTop + Math.max(2f, res.padW * 0.15f)) * sy;   // no meio da raquete
        float tgt = res.targetX * sx;
        // a raquete não passa da parede: não pede além disso (senão o offset aprende errado)
        float half = res.padW * sx / 2f;
        tgt = Math.max(engine.left() * sx + half, Math.min(engine.right() * sx - half, tgt));

        // aprende o deslocamento dedo↔raquete quando o dedo está parado
        if (bot.isDown()) {
            float fx = bot.fingerX();
            if (Math.abs(fx - lastCmd) > 2) { lastCmd = fx; cmdSince = now; }
            else if (now - cmdSince > 150) offset = offset * 0.7f + 0.3f * (fx - padScreenX);
        } else {
            offset = 0;
            tgt = padScreenX;              // primeiro toque em cima da raquete
        }
        float fx = tgt + offset;
        float minX = engine.left() * sx + 2, maxX = engine.right() * sx - 2;
        if (fx < minX) fx = minX;
        if (fx > maxX) fx = maxX;
        bot.hold(fx, fingerY);

        if ((frames % 5) == 0) {
            st = String.format(Locale.US, "ON %.0ffps %.1fms%s", fps, procMs, res.predicted
                    ? String.format(Locale.US, " ⏱%.2fs", res.timeToHit) : "");
            bot.setStatus(st);
        }
    }

    private void startAsForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel("cap", "Captura do AutoPaddle", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(ch);
        Notification n = new Notification.Builder(this, "cap")
                .setContentTitle("AutoPaddle ativo")
                .setContentText("Lendo a tela para jogar")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setOngoing(true)
                .build();
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
    }

    private void cleanup() {
        running = false;
        BotAccessibilityService bot = BotAccessibilityService.instance;
        if (bot != null) { bot.release(); bot.setStatus("BOT OFF"); }
        if (display != null) { display.release(); display = null; }
        if (reader != null) { reader.close(); reader = null; }
    }

    @Override
    public void onDestroy() {
        if (handler != null) handler.post(this::cleanup);
        if (projection != null) { projection.stop(); projection = null; }
        if (thread != null) thread.quitSafely();
        running = false;
        super.onDestroy();
    }
}
