# AutoPaddle — protótipo de motor que joga sozinho

Joga o minigame da raquete com emoji (fundo amarelo, raquete preta, bola‑emoji).
Android 14 ou mais novo (feito pensando no Android 16).

## Como o motor funciona
1. **Visão** (`Engine.java`): captura a tela reduzida para 360 px de largura, acha a área amarela
   do jogo, a raquete (maior faixa preta na parte de baixo) e a bola (maior mancha laranja/amarela).
   Leva menos de 1 ms por frame.
2. **Física**: a bola anda em linha reta e reflete nas laterais e no topo. O motor ajusta uma reta
   com todos os pontos desde a última batida (direção dx/dy, que não depende do relógio) e
   "desdobra" as reflexões para saber exatamente em que X ela vai chegar na altura da raquete.
3. **Controle**: um dedo virtual (serviço de acessibilidade) fica pressionado na raquete e arrasta
   para o X previsto, em pedaços de 16 ms. Se o jogo mover a raquete de forma relativa, o app
   aprende o deslocamento dedo↔raquete sozinho.

Teste no vídeo de exemplo: a 0,3 s da batida, erro máximo de ~12 px (escala 360) contra ~45 px de
margem da raquete.

## Gerar o APK (sem instalar nada no PC)
1. Crie um repositório no GitHub e envie esta pasta inteira (pode ser pelo site: "Add file → Upload files",
   mantendo a pasta `.github`).
2. Vá na aba **Actions** → "Gerar APK". Ele roda sozinho a cada envio (ou clique em "Run workflow").
3. Quando terminar (~3 min), abra a execução e baixe **AutoPaddle-apk** (vem um .zip com o `app-debug.apk`).

Com Android Studio também funciona: abra a pasta e clique em Run.

## Instalar e usar no celular
1. Instale o APK (permita "instalar apps desconhecidos").
2. **Android 13+ bloqueia acessibilidade de app instalado fora da Play Store.** Antes de ativar:
   Configurações → Apps → AutoPaddle → menu ⋮ → **Permitir configurações restritas**.
3. Abra o AutoPaddle → "1. Abrir acessibilidade" → ative **AutoPaddle**.
4. "2. Iniciar captura" → aceite (tela inteira).
5. Abra o jogo, comece uma partida e toque no **botão azul flutuante** (dá pra arrastá-lo).
   Ele mostra `ON 60fps 0.8ms ⏱0.45s` quando está jogando.

## Caixa-preta (registro de erros)
Não dá para gravar a tela ao mesmo tempo, porque o Android só permite uma captura por vez.
Por isso o próprio app registra o que vê. Quando ele erra a bola ou perde o reconhecimento
depois de 1,5 s jogando, salva em **Download/AutoPaddle**:
- `..._errou.csv` / `..._perdeu-bola.csv`: os últimos ~30 s, quadro a quadro (bola, raquete,
  alvo previsto, posição do dedo, fps, tempo de processamento);
- `..._errou.png`: os últimos ~0,5 s em 6 imagens lado a lado.
Também há o botão "Salvar registro agora" no app.

## Ajustes, se precisar
- Bola não detectada: em `Engine.findBall`, o teste é `R > 150 && R - B > 110 && B <= fundoB - 40` (o emoji tem bem menos azul que o fundo; o placar não). O tamanho da bola é medido nos 30 primeiros quadros e travado, para não confundir com o placar ou o X.
- Raquete: pixels com R, G e B < 70 nos 30% de baixo da área do jogo.
- Dedo no lugar errado verticalmente: `fingerY` em `CaptureService.control`.

## Testar o motor no PC com um vídeo
```
ffmpeg -i video.mp4 -vf scale=360:640 -pix_fmt rgba -f rawvideo frames.raw
javac -d cls app/src/main/java/com/autopaddle/Engine.java tools/EngineTest.java
java -cp cls EngineTest frames.raw 360 640 30
python3 tools/eval.py      # erro da previsão em cada batida
```
