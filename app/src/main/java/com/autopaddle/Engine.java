package com.autopaddle;

import java.nio.ByteBuffer;

/**
 * Motor do AutoPaddle: visão + previsão. Java puro (sem Android), para poder
 * ser testado no PC com frames de vídeo.
 *
 * Física observada no jogo: a bola anda em linha reta com velocidade constante,
 * reflete nas paredes laterais e no topo, e volta ao bater na raquete.
 * Então a posição de queda é calculada "desdobrando" as reflexões.
 *
 * Coordenadas: pixels da imagem capturada (pode ser reduzida).
 */
public class Engine {

    public static class Result {
        public boolean playfieldOk, ballFound, paddleFound, gameOver, predicted;
        public float ballX, ballY, ballR;
        public float vx, vy;              // px/s
        public float padX, padW, padTop;
        public float targetX;             // onde o centro da raquete deve estar
        public float timeToHit;           // s
    }

    // ---- estado ----
    private int left, right, top, bottom;       // área de jogo
    private int bgR = 253, bgG = 242, bgB = 154;
    private int frameNo = 0;
    private boolean fieldOk = false;

    private static final int HMAX = 60;
    private final double[] ht = new double[HMAX], hx = new double[HMAX], hy = new double[HMAX];
    private int hn = 0;
    private double lastVx = 0, lastVy = 0;
    private float lastPadTop = -1, lastPadX = -1, lastPadW = -1;
    private float lastR = -1;
    private final float[] rSamples = new float[30];
    private int rCount = 0;
    private boolean rFrozen = false;

    // grade de células para achar a maior mancha (bola)
    private static final int CELL = 3;
    private int[] cellCount = new int[0], label = new int[0], queue = new int[0];
    private long[] sumX = new long[0], sumY = new long[0];

    public final Result r = new Result();

    public void reset() { hn = 0; lastVx = lastVy = 0; }

    /** buf: RGBA_8888, pixelStride 4. t em segundos (monotônico). */
    private byte[] px = new byte[0];

    public Result process(ByteBuffer src, int w, int h, int rowStride, double t) {
        int need = rowStride * (h - 1) + w * 4;
        if (px.length < need) px = new byte[need];
        src.position(0);
        src.get(px, 0, Math.min(need, src.remaining()));
        src.position(0);
        byte[] buf = px;
        Result o = r;
        o.ballFound = o.paddleFound = o.gameOver = o.predicted = false;

        updateBackground(buf, w, h, rowStride);
        if (!fieldOk || (frameNo % 30) == 0) detectField(buf, w, h, rowStride);
        frameNo++;
        o.playfieldOk = fieldOk;
        if (!fieldOk) return o;

        findPaddle(buf, rowStride, o);
        findBall(buf, rowStride, o);

        if (o.gameOver || !o.ballFound) {
            if (!o.ballFound) hn = 0;
            o.targetX = (left + right) / 2f;
            return o;
        }
        track(t, o.ballX, o.ballY);
        predict(o);
        return o;
    }

    // ---------------------------------------------------------------- fundo
    private int pix(byte[] b, int x, int y, int rs, int c) {
        return b[y * rs + x * 4 + c] & 0xff;
    }

    private void updateBackground(byte[] b, int w, int h, int rs) {
        // mediana de uma grade esparsa no meio da tela
        int n = 0;
        int[] rr = new int[49], gg = new int[49], bb = new int[49];
        for (int j = 0; j < 7; j++) for (int i = 0; i < 7; i++) {
            int x = w * (2 + i) / 11, y = h * (2 + j) / 11;
            rr[n] = pix(b, x, y, rs, 0); gg[n] = pix(b, x, y, rs, 1); bb[n] = pix(b, x, y, rs, 2); n++;
        }
        java.util.Arrays.sort(rr); java.util.Arrays.sort(gg); java.util.Arrays.sort(bb);
        bgR = rr[24]; bgG = gg[24]; bgB = bb[24];
    }

    private boolean isBg(byte[] b, int x, int y, int rs) {
        return Math.abs(pix(b, x, y, rs, 0) - bgR) < 28 && Math.abs(pix(b, x, y, rs, 1) - bgG) < 28
                && Math.abs(pix(b, x, y, rs, 2) - bgB) < 40;
    }

    private void detectField(byte[] b, int w, int h, int rs) {
        // fundo claro (o jogo troca de cor com o placar: amarelo, rosa, lilás...)
        if (Math.max(bgR, Math.max(bgG, bgB)) < 150) { fieldOk = false; return; }
        // várias linhas/colunas: a bola ou a raquete só atrapalham uma delas
        int l = w, rt = 0;
        for (int pct = 35; pct <= 55; pct += 10) {
            int y = h * pct / 100;
            int a = 0; while (a < w / 2 && !runBgX(b, a, y, rs, 1)) a++;
            int c = w - 1; while (c > w / 2 && !runBgX(b, c, y, rs, -1)) c--;
            if (a < l) l = a;
            if (c > rt) rt = c;
        }
        int tp = h, bt = 0;
        for (int k = 1; k <= 3; k++) {
            int x = l + (rt - l) * k / 8;      // 1/8, 2/8, 3/8: longe do placar no meio
            int a = 0; while (a < h / 2 && !runBgY(b, x, a, rs, 1)) a++;
            int c = h - 1; while (c > h / 2 && !runBgY(b, x, c, rs, -1)) c--;
            if (a < tp) tp = a;
            if (c > bt) bt = c;
        }
        if (rt - l < w / 3 || bt - tp < h / 3) { fieldOk = false; return; }
        left = l; right = rt; top = tp; bottom = bt; fieldOk = true;
    }

    private boolean runBgX(byte[] b, int x, int y, int rs, int d) {
        for (int k = 0; k < 4; k++) if (!isBg(b, x + d * k, y, rs)) return false;
        return true;
    }

    private boolean runBgY(byte[] b, int x, int y, int rs, int d) {
        for (int k = 0; k < 4; k++) if (!isBg(b, x, y + d * k, rs)) return false;
        return true;
    }

    // -------------------------------------------------------------- raquete
    private int[] colCnt = new int[0], colTop = new int[0];

    private void findPaddle(byte[] b, int rs, Result o) {
        if (!findPaddle(b, rs, o, false)) findPaddle(b, rs, o, true);
    }

    private boolean findPaddle(byte[] b, int rs, Result o, boolean anyColor) {
        int fw = right - left + 1, fh = bottom - top + 1;
        if (colCnt.length < fw) { colCnt = new int[fw]; colTop = new int[fw]; }
        int y0 = top + fh * 70 / 100;
        for (int i = 0; i < fw; i++) { colCnt[i] = 0; colTop[i] = Integer.MAX_VALUE; }
        for (int y = y0; y <= bottom; y++) {
            int base = y * rs;
            for (int x = left; x <= right; x++) {
                int p = base + x * 4;
                int R = b[p] & 0xff, G = b[p + 1] & 0xff, B = b[p + 2] & 0xff;
                boolean on = anyColor
                        ? Math.abs(R - bgR) + Math.abs(G - bgG) + Math.abs(B - bgB) >= 150
                        : R < 70 && G < 70 && B < 70;
                if (on) {
                    int i = x - left;
                    colCnt[i]++;
                    if (y < colTop[i]) colTop[i] = y;
                }
            }
        }
        int minH = Math.max(3, fh / 60);
        int bestS = -1, bestL = 0, s = -1;
        for (int i = 0; i <= fw; i++) {
            boolean on = i < fw && colCnt[i] >= minH;
            if (on && s < 0) s = i;
            if (!on && s >= 0) { if (i - s > bestL) { bestL = i - s; bestS = s; } s = -1; }
        }
        if (bestL < fw / 12) return false;
        // topo = mediana do topo das colunas centrais
        int mid = bestS + bestL / 2;
        o.padTop = colTop[mid];
        o.padX = left + bestS + bestL / 2f;
        o.padW = bestL;
        o.paddleFound = true;
        lastPadTop = o.padTop; lastPadX = o.padX; lastPadW = o.padW;
        return true;
    }

    // ----------------------------------------------------------------- bola
    private void findBall(byte[] b, int rs, Result o) {
        findBall(b, rs, o, false);                       // 1º: pela cor do emoji
        if (!o.ballFound && !o.gameOver && rFrozen) findBall(b, rs, o, true);   // 2º: o que destoa do fundo
    }

    private void findBall(byte[] b, int rs, Result o, boolean bgLikeBall) {
        int cw = (right - left) / CELL + 1, ch = (bottom - top) / CELL + 1, nc = cw * ch;
        if (cellCount.length < nc) {
            cellCount = new int[nc]; label = new int[nc]; queue = new int[nc];
            sumX = new long[nc]; sumY = new long[nc];
        }
        for (int i = 0; i < nc; i++) { cellCount[i] = 0; label[i] = 0; sumX[i] = 0; sumY[i] = 0; }
        final int fr = bgR, fg = bgG, fb = bgB;
        int total = 0;
        for (int y = top; y <= bottom; y++) {
            int base = y * rs, cy = (y - top) / CELL;
            for (int x = left; x <= right; x++) {
                int p = base + x * 4;
                int R = b[p] & 0xff, G = b[p + 1] & 0xff, B = b[p + 2] & 0xff;
                int dist = Math.abs(R - fr) + Math.abs(G - fg) + Math.abs(B - fb);
                boolean hit;
                // emoji: amarelo/laranja com BEM menos azul que o fundo (separa do placar,
                // que tem a mesma cor do fundo só que mais escura)
                if (!bgLikeBall) hit = R > 150 && R - B > 110 && B <= fb - 40;
                else hit = dist >= 110 && R + G + B > 200;   // fundo parecido: só "diferente do fundo"
                if (hit) {
                    int c = cy * cw + (x - left) / CELL;
                    cellCount[c]++; sumX[c] += x; sumY[c] += y; total++;
                }
            }
        }
        if (total == 0) return;
        // componentes conexas nas células (8-vizinhança)
        int bestLab = 0, bestN = 0, lab = 0, bigBlobs = 0;
        long bsx = 0, bsy = 0; int bx0 = 0, bx1 = 0, by0 = 0, by1 = 0;
        int minCell = 2;
        double rr0 = lastR > 0 ? lastR : (right - left) * 0.05;
        double expect = 0.57 * Math.PI * rr0 * rr0;     // fração do círculo que passa no teste de cor
        double bestScore = 1e9;
        for (int i = 0; i < nc; i++) {
            if (cellCount[i] < minCell || label[i] != 0) continue;
            lab++;
            int qh = 0, qt = 0; queue[qt++] = i; label[i] = lab;
            int n = 0; long sx = 0, sy = 0; int x0 = 1 << 30, x1 = -1, y0 = 1 << 30, y1 = -1;
            while (qh < qt) {
                int c = queue[qh++];
                n += cellCount[c]; sx += sumX[c]; sy += sumY[c];
                int cx = c % cw, cy = c / cw;
                if (cx < x0) x0 = cx; if (cx > x1) x1 = cx; if (cy < y0) y0 = cy; if (cy > y1) y1 = cy;
                for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                    int nx = cx + dx, ny = cy + dy;
                    if (nx < 0 || ny < 0 || nx >= cw || ny >= ch) continue;
                    int nn = ny * cw + nx;
                    if (label[nn] == 0 && cellCount[nn] >= minCell) { label[nn] = lab; queue[qt++] = nn; }
                }
            }
            if (lastR > 0 && n > 0.3 * Math.PI * lastR * lastR * 0.6) bigBlobs++;
            // escolhe a mancha com o tamanho mais parecido com o da bola (o placar é bem maior)
            double sc = Math.abs(Math.log(Math.max(1, n) / expect));
            float rc = Math.max(x1 - x0 + 1, y1 - y0 + 1) * CELL / 2f;
            boolean sizeOk = rFrozen
                    ? rc >= 0.6f * lastR && rc <= 1.5f * lastR && n >= 0.3 * expect && n <= 2.5 * expect
                    : rc >= 0.02f * (right - left) && rc <= 0.09f * (right - left) && n < expect * 2.5;
            if (n >= 15 && sizeOk && sc < bestScore) {
                bestScore = sc; bestN = n; bestLab = lab; bsx = sx; bsy = sy; bx0 = x0; bx1 = x1; by0 = y0; by1 = y1;
            }
        }
        int fieldArea = (right - left) * (bottom - top);
        // tela de "Fim de jogo": chuva de emojis
        if (bigBlobs >= 4 || total > fieldArea / 25) { o.gameOver = true; return; }
        if (bestN < 15) return;
        o.ballX = (float) bsx / bestN;
        o.ballY = (float) bsy / bestN;
        float rad = Math.max(bx1 - bx0 + 1, by1 - by0 + 1) * CELL / 2f;
        // a bola não muda de tamanho: mede nas primeiras 30 vezes e trava (mediana)
        if (!rFrozen) {
            rSamples[rCount++] = rad;
            lastR = rad;
            if (rCount == rSamples.length) {
                float[] c = rSamples.clone(); java.util.Arrays.sort(c);
                lastR = c[c.length / 2]; rFrozen = true;
            }
        }
        o.ballR = lastR;
        o.ballFound = true;
    }

    // ------------------------------------------------------------ rastreio
    private void track(double t, double x, double y) {
        if (hn > 0) {
            double dt = t - ht[hn - 1];
            if (dt <= 0) return;
            if (dt > 0.25) hn = 0;          // perdeu frames demais
        }
        if (hn >= 2) {
            double dx = x - hx[hn - 1], dy = y - hy[hn - 1];
            double eps = 0.5;
            boolean flipX = lastVx != 0 && Math.signum(dx) != Math.signum(lastVx) && Math.abs(dx) > eps;
            boolean flipY = lastVy != 0 && Math.signum(dy) != Math.signum(lastVy) && Math.abs(dy) > eps;
            if (flipX || flipY) {          // bateu em algo: recomeça a reta só com pontos novos
                // mantém o sinal antigo do eixo que não virou (para o fallback por velocidade)
                hn = 0;
                lastVx = lastVy = 0;
            }
        }
        if (hn == HMAX) {
            System.arraycopy(ht, 1, ht, 0, HMAX - 1);
            System.arraycopy(hx, 1, hx, 0, HMAX - 1);
            System.arraycopy(hy, 1, hy, 0, HMAX - 1);
            hn--;
        }
        ht[hn] = t; hx[hn] = x; hy[hn] = y; hn++;
        if (hn >= 2) {
            // velocidade pelo tempo (usada só para sinal e tempo até a raquete),
            // com os últimos pontos
            int k0 = Math.max(0, hn - 6), n = hn - k0;
            double mt = 0, mx = 0, my = 0;
            for (int i = k0; i < hn; i++) { mt += ht[i]; mx += hx[i]; my += hy[i]; }
            mt /= n; mx /= n; my /= n;
            double stt = 0, stx = 0, sty = 0;
            for (int i = k0; i < hn; i++) {
                double d = ht[i] - mt; stt += d * d; stx += d * (hx[i] - mx); sty += d * (hy[i] - my);
            }
            if (stt > 0) { lastVx = stx / stt; lastVy = sty / stt; }
            // direção (dx/dy) com TODOS os pontos do trecho reto: não depende
            // do relógio e a oscilação do emoji girando se cancela
            double ay = 0, ax = 0;
            for (int i = 0; i < hn; i++) { ay += hy[i]; ax += hx[i]; }
            ay /= hn; ax /= hn;
            double syy = 0, syx = 0;
            for (int i = 0; i < hn; i++) { double d = hy[i] - ay; syy += d * d; syx += d * (hx[i] - ax); }
            if (syy > 0) slope = syx / syy;
            // posição suavizada: ponto da reta ajustada na altura atual
            fitX = ax + slope * (y - ay);
        }
    }

    private double slope = 0, fitX = 0;
    public static double SLOPE_PRIOR = 1.0;
    public static double SLOPE_PRIOR_PX = 600;  // em px da captura (360 de largura); medido no vídeo

    // ------------------------------------------------------------- previsão
    private static double fold(double x, double a, double b) {
        double L = b - a;
        if (L <= 0) return (a + b) / 2;
        double u = (x - a) % (2 * L);
        if (u < 0) u += 2 * L;
        if (u > L) u = 2 * L - u;
        return a + u;
    }

    private void predict(Result o) {
        o.vx = (float) lastVx; o.vy = (float) lastVy;
        float padTop = o.paddleFound ? o.padTop : (lastPadTop > 0 ? lastPadTop : bottom - (bottom - top) * 0.08f);
        double rad = o.ballR;
        double yHit = padTop - rad;
        double xMin = left + rad, xMax = right - rad, yTop = top + rad;
        double x = o.ballX, y = o.ballY, vx = lastVx, vy = lastVy;
        double speedY = Math.abs(vy);
        if (hn < 2 || speedY < 30) {        // ainda sem velocidade confiável: segue a bola
            o.targetX = o.ballX;
            return;
        }
        // distância vertical que falta percorrer até a raquete
        double dist = vy > 0 ? (yHit - y) : (y - yTop) + (yHit - yTop);
        if (dist < 0) dist = 0;
        // deslocamento horizontal por unidade de distância vertical, com sinal de vx.
        // No jogo a inclinação fica perto de 1 (45°); com poucos pontos a medida é
        // ruidosa, então mistura com esse valor até o trecho ter altura suficiente.
        double span = Math.abs(hy[hn - 1] - hy[0]);
        double w = span / (span + SLOPE_PRIOR_PX);
        double meas = hn >= 5 ? Math.abs(slope) : Math.abs(vx) / speedY;
        double s = (w * meas + (1 - w) * SLOPE_PRIOR) * Math.signum(vx);
        double xs = hn >= 5 ? fitX : x;
        o.timeToHit = (float) (dist / speedY);
        o.targetX = (float) fold(xs + s * dist, xMin, xMax);
        o.predicted = true;
    }

    public int left() { return left; }
    public int right() { return right; }
    public int top() { return top; }
    public int bottom() { return bottom; }
}
