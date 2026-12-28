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
    private float lastFx = -1, lastFy = -1;
    private long lastGoodMs = 0, lastSaveMs = -100000;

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
            float cmd = control(res);
            long tms = img.getTimestamp() / 1000000L;
            log(tms, res, cmd);
            if ((++totalFrames % 6) == 0) snapshot(buf, img.getWidth(), img.getHeight(), pl.getRowStride());
            checkEvents(res, cmd);
        } finally {
            img.close();
        }
    }

    /** Devolve o X de tela pedido para o dedo, ou NaN se o dedo foi solto. */
    private float control(Engine.Result res) {
        long now = SystemClock.uptimeMillis();
        frames++;
        if (now - fpsT0 >= 1000) { fps = frames * 1000f / (now - fpsT0); frames = 0; fpsT0 = now; }

        BotAccessibilityService bot = BotAccessibilityService.instance;
        if (bot == null) return Float.NaN;
        if (res.ballFound) lastBallMs = now;

        String st;
        if (!BotAccessibilityService.botOn) {
            st = String.format(Locale.US, "BOT OFF  %.0ffps", fps);
            if ((frames % 10) == 0) bot.setStatus(st);
            return Float.NaN;
        }
        float sx = screenW / (float) capW, sy = screenH / (float) capH;
        boolean lost = now - lastBallMs > 600;
        if (!res.playfieldOk || res.gameOver || lost || !res.paddleFound) {
            // falha de um quadro só: segura o dedo onde estava em vez de soltar
            if (!res.gameOver && !lost && lastFx >= 0 && now - lastGoodMs < 250) {
                bot.hold(lastFx, lastFy);
                return lastFx;
            }
            bot.release();
            lastFx = -1;
            offset = 0; lastCmd = -1; engine.reset();
            st = res.gameOver ? "FIM DE JOGO" : "procurando…";
            if ((frames % 5) == 0) bot.setStatus(st);
            return Float.NaN;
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
        lastFx = fx; lastFy = fingerY; lastGoodMs = now;

        if ((frames % 5) == 0) {
            st = String.format(Locale.US, "ON %.0ffps %.1fms%s", fps, procMs, res.predicted
                    ? String.format(Locale.US, " ⏱%.2fs", res.timeToHit) : "");
            bot.setStatus(st);
        }
        return fx;
    }

    // ------------------------------------------------- caixa-preta (registro)
    public static volatile boolean saveRequested = false;
    private static final int RING = 1800;            // ~30 s a 60 fps
    private final String[] ring = new String[RING];
    private int ringPos = 0, ringCount = 0;
    private long totalFrames = 0;
    private final byte[][] snaps = new byte[6][];
    private int snapPos = 0, snapW, snapH;
    private long playingSince = -1;

    private void log(long tms, Engine.Result r, float cmd) {
        BotAccessibilityService bot = BotAccessibilityService.instance;
        ring[ringPos] = String.format(Locale.US,
                "%d,%d,%d,%d,%d,%.1f,%.1f,%.1f,%d,%.1f,%.1f,%.1f,%d,%.1f,%.3f,%.0f,%.0f,%.1f,%d,%.1f,%.1f,%.2f,%.0f",
                tms, BotAccessibilityService.botOn ? 1 : 0, r.playfieldOk ? 1 : 0, r.gameOver ? 1 : 0,
                r.ballFound ? 1 : 0, r.ballX, r.ballY, r.ballR,
                r.paddleFound ? 1 : 0, r.padX, r.padW, r.padTop,
                r.predicted ? 1 : 0, r.targetX, r.timeToHit, r.vx, r.vy,
                cmd, bot != null && bot.isDown() ? 1 : 0, bot != null ? bot.fingerX() : -1f,
                offset, procMs, fps);
        ringPos = (ringPos + 1) % RING;
        if (ringCount < RING) ringCount++;
    }

    private void snapshot(ByteBuffer buf, int w, int h, int rs) {
        byte[] d = snaps[snapPos];
        if (d == null || d.length != w * h * 4) d = snaps[snapPos] = new byte[w * h * 4];
        for (int y = 0; y < h; y++) { buf.position(y * rs); buf.get(d, y * w * 4, w * 4); }
        buf.rewind();
        snapW = w; snapH = h;
        snapPos = (snapPos + 1) % snaps.length;
    }

    private void checkEvents(Engine.Result r, float cmd) {
        long now = SystemClock.uptimeMillis();
        boolean playing = !Float.isNaN(cmd);
        if (playing) { if (playingSince < 0) playingSince = now; }
        else {
            // estava jogando há pelo menos 1,5 s e parou: errou a bola ou perdeu o reconhecimento
            if (playingSince > 0 && now - playingSince > 1500)
                save(r.gameOver ? "errou" : (r.playfieldOk ? "perdeu-bola" : "perdeu-tela"));
            playingSince = -1;
        }
        if (saveRequested) { saveRequested = false; save("manual"); }
    }

    private void save(String reason) {
        long now = SystemClock.uptimeMillis();
        if (!reason.equals("manual") && now - lastSaveMs < 5000) return;
        lastSaveMs = now;
        // copia tudo agora (thread da captura) e grava em outra thread
        StringBuilder sb = new StringBuilder(ringCount * 120 + 400);
        sb.append("# AutoPaddle ").append(reason).append(" tela=").append(screenW).append('x').append(screenH)
          .append(" captura=").append(capW).append('x').append(capH)
          .append(" campo=").append(engine.left()).append(',').append(engine.right()).append(',')
          .append(engine.top()).append(',').append(engine.bottom()).append('\n');
        sb.append("t_ms,bot,campo,fim,bola,bx,by,br,raq,px,pw,ptop,prev,alvo,tempo,vx,vy,dedo_cmd,dedo_down,dedo_x,offset,proc_ms,fps\n");
        int start = (ringPos - ringCount + RING) % RING;
        for (int i = 0; i < ringCount; i++) sb.append(ring[(start + i) % RING]).append('\n');
        final String csv = sb.toString();
        final int n = snaps.length, w = snapW, h = snapH;
        final byte[][] frames = new byte[n][];
        for (int k = 0; k < n; k++) {               // do mais antigo para o mais novo
            byte[] src = snaps[(snapPos + k) % n];
            frames[k] = src == null ? null : src.clone();
        }
        final String name = "autopaddle_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(new java.util.Date()) + "_" + reason;
        new Thread(() -> {
            boolean ok = writeDownload(name + ".csv", "text/csv", csv.getBytes());
            if (w > 0) {
                android.graphics.Bitmap all = android.graphics.Bitmap.createBitmap(w * n, h,
                        android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Canvas c = new android.graphics.Canvas(all);
                for (int k = 0; k < n; k++) {
                    if (frames[k] == null) continue;
                    android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(w, h,
                            android.graphics.Bitmap.Config.ARGB_8888);
                    b.copyPixelsFromBuffer(ByteBuffer.wrap(frames[k]));
                    c.drawBitmap(b, k * w, 0, null);
                    b.recycle();
                }
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                all.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bos);
                all.recycle();
                ok &= writeDownload(name + ".png", "image/png", bos.toByteArray());
            }
            BotAccessibilityService bot = BotAccessibilityService.instance;
            if (bot != null) bot.setStatus(ok ? "registro salvo 💾" : "falhou ao salvar");
        }).start();
    }

    private boolean writeDownload(String name, String mime, byte[] data) {
        try {
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime);
            cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                    android.os.Environment.DIRECTORY_DOWNLOADS + "/AutoPaddle");
            android.net.Uri u = getContentResolver().insert(
                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (u == null) return false;
            try (java.io.OutputStream os = getContentResolver().openOutputStream(u)) {
                if (os == null) return false;
                os.write(data);
            }
            return true;
        } catch (Exception e) {
            return false;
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
