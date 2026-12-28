package com.autopaddle;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.TextView;

/**
 * "Dedo virtual": mantém um toque pressionado e arrasta para onde o motor mandar,
 * usando gestos contínuos (continueStroke). Também mostra o botão flutuante ON/OFF.
 */
public class BotAccessibilityService extends AccessibilityService {

    public static volatile BotAccessibilityService instance;
    public static volatile boolean botOn = false;

    private static final long SEG_MS = 8;    // duração de cada pedaço do arrasto

    private final Handler main = new Handler(Looper.getMainLooper());
    private GestureDescription.StrokeDescription last;
    private boolean inFlight = false, down = false, wantDown = false;
    private float curX, curY, tgtX, tgtY;
    private boolean wiggle = false;

    private TextView button;
    private WindowManager wm;

    @Override
    protected void onServiceConnected() {
        instance = this;
        addOverlay();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override
    public void onInterrupt() { }

    @Override
    public void onDestroy() {
        instance = null;
        botOn = false;
        try { if (button != null) wm.removeView(button); } catch (Exception ignored) { }
        super.onDestroy();
    }

    // ------------------------------------------------------ API para o motor
    /** Pede o dedo pressionado em (x,y) de tela. Pode ser chamado de qualquer thread. */
    public void hold(float x, float y) {
        main.post(() -> { tgtX = x; tgtY = y; wantDown = true; pump(); });
    }

    /** Solta o dedo. */
    public void release() {
        main.post(() -> { wantDown = false; pump(); });
    }

    public boolean isDown() { return down; }
    public float fingerX() { return curX; }

    public void setStatus(String s) {
        main.post(() -> { if (button != null) button.setText(s); });
    }

    // ------------------------------------------------------------ gestos
    private void pump() {
        if (inFlight) return;
        GestureDescription.StrokeDescription stroke;
        Path p = new Path();
        float x = Math.max(1, tgtX), y = Math.max(1, tgtY);
        if (!wantDown) {
            if (!down || last == null) { down = false; return; }
            p.moveTo(curX, curY);
            stroke = last.continueStroke(p, 0, 1, false);      // levanta o dedo
        } else if (!down || last == null) {
            p.moveTo(x, y);
            stroke = new GestureDescription.StrokeDescription(p, 0, SEG_MS, true);
            curX = x; curY = y;
        } else {
            // pequeno vaivém vertical de 1 px mantém o caminho com comprimento > 0
            wiggle = !wiggle;
            float ny = y + (wiggle ? 1 : 0);
            p.moveTo(curX, curY);
            p.lineTo(x, ny);
            stroke = last.continueStroke(p, 0, SEG_MS, true);
            curX = x; curY = ny;
        }
        final boolean lifting = !wantDown;
        GestureDescription g = new GestureDescription.Builder().addStroke(stroke).build();
        inFlight = true;
        last = stroke;
        boolean ok = dispatchGesture(g, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription gd) {
                inFlight = false;
                if (lifting) { down = false; last = null; } else down = true;
                if (wantDown || down) pump();
            }
            @Override public void onCancelled(GestureDescription gd) {
                inFlight = false; down = false; last = null;
                if (wantDown) main.postDelayed(BotAccessibilityService.this::pump, 30);
            }
        }, main);
        if (!ok) { inFlight = false; down = false; last = null; }
    }

    // ------------------------------------------------------ botão flutuante
    private void addOverlay() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        button = new TextView(this);
        button.setText("BOT OFF");
        button.setTextColor(Color.WHITE);
        button.setTextSize(13);
        button.setPadding(28, 18, 28, 18);
        button.setBackgroundColor(Color.argb(200, 60, 60, 160));   // azul: não confunde com bola/raquete
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0;
        lp.y = getResources().getDisplayMetrics().heightPixels / 3;
        final float[] start = new float[4];
        final boolean[] moved = {false};
        button.setOnTouchListener((v, e) -> {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    start[0] = e.getRawX(); start[1] = e.getRawY(); start[2] = lp.x; start[3] = lp.y;
                    moved[0] = false; return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - start[0], dy = e.getRawY() - start[1];
                    if (Math.abs(dx) + Math.abs(dy) > 20) moved[0] = true;
                    if (moved[0]) { lp.x = (int) (start[2] + dx); lp.y = (int) (start[3] + dy); wm.updateViewLayout(button, lp); }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved[0]) toggle();
                    return true;
            }
            return false;
        });
        wm.addView(button, lp);
    }

    private void toggle() {
        botOn = !botOn;
        if (!botOn) release();
        if (CaptureService.running) button.setText(botOn ? "BOT ON" : "BOT OFF");
        else button.setText(botOn ? "ON (sem captura!)" : "BOT OFF");
    }
}
