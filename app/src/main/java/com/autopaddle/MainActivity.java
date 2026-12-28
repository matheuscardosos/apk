package com.autopaddle;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private static final int REQ_CAPTURE = 7;
    private TextView status;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(48, 160, 48, 48);
        root.setBackgroundColor(Color.rgb(250, 248, 240));

        TextView title = new TextView(this);
        title.setText("AutoPaddle");
        title.setTextSize(30);
        title.setTextColor(Color.BLACK);
        root.addView(title);

        TextView help = new TextView(this);
        help.setTextSize(15);
        help.setTextColor(Color.DKGRAY);
        help.setPadding(0, 24, 0, 24);
        help.setText("1. Ative o serviço de acessibilidade \"AutoPaddle\" (é ele que toca na tela).\n"
                + "2. Toque em Iniciar captura e escolha \"Tela inteira\".\n"
                + "3. Abra o jogo e toque no botão azul flutuante para ligar o bot.\n"
                + "Quando ele errar, salva sozinho um registro em Download/AutoPaddle (.csv + .png).");
        root.addView(help);

        Button acc = new Button(this);
        acc.setText("1. Abrir acessibilidade");
        acc.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        root.addView(acc);

        Button start = new Button(this);
        start.setText("2. Iniciar captura");
        start.setOnClickListener(v -> startCapture());
        root.addView(start);

        Button stop = new Button(this);
        stop.setText("Parar tudo");
        stop.setOnClickListener(v -> {
            BotAccessibilityService.botOn = false;
            stopService(new Intent(this, CaptureService.class));
            refresh();
        });
        root.addView(stop);

        Button save = new Button(this);
        save.setText("Salvar registro agora");
        save.setOnClickListener(v -> {
            if (!CaptureService.running) { Toast.makeText(this, "A captura não está rodando", Toast.LENGTH_SHORT).show(); return; }
            CaptureService.saveRequested = true;
            Toast.makeText(this, "Salvo em Download/AutoPaddle", Toast.LENGTH_SHORT).show();
        });
        root.addView(save);

        status = new TextView(this);
        status.setTextSize(15);
        status.setPadding(0, 32, 0, 0);
        root.addView(status);

        setContentView(root);

        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        boolean acc = BotAccessibilityService.instance != null;
        status.setText("Acessibilidade: " + (acc ? "ATIVA ✅" : "desligada ❌")
                + "\nCaptura de tela: " + (CaptureService.running ? "rodando ✅" : "parada"));
    }

    private void startCapture() {
        if (BotAccessibilityService.instance == null) {
            Toast.makeText(this, "Ative a acessibilidade primeiro", Toast.LENGTH_LONG).show();
            return;
        }
        MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
        // força a captura da tela inteira (não de um app só)
        Intent i = mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay());
        startActivityForResult(i, REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int req, int code, Intent data) {
        super.onActivityResult(req, code, data);
        if (req != REQ_CAPTURE) return;
        if (code != RESULT_OK || data == null) {
            Toast.makeText(this, "Captura não autorizada", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent s = new Intent(this, CaptureService.class);
        s.putExtra(CaptureService.EXTRA_CODE, code);
        s.putExtra(CaptureService.EXTRA_DATA, data);
        startForegroundService(s);
        Toast.makeText(this, "Pronto! Abra o jogo e toque no botão azul", Toast.LENGTH_LONG).show();
        refresh();
    }
}
