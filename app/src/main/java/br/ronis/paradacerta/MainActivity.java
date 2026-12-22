package br.ronis.paradacerta;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tela do MAPA (v0.11) — barra de rota reta no topo com Partida
 * (padrão: minha posição) e Destino, os dois visíveis e tocáveis,
 * inverter, limpar destino e usar posição atual. Rotas alternativas
 * para escolher antes de iniciar, recomendada primeiro, sem atalho
 * por areia. No resto o mapa manda: tempo/distância/chegada,
 * instrução em viagem e iniciar/seguir. Resumo, paradas e tanque
 * moram no Plano e nos Ajustes; posto próximo vira toast. A
 * sinalização da rua vale acima de qualquer instrução do app.
 */
public class MainActivity extends Activity {

    MapaView mapa;
    TextView partidaTxt, destinoTxt, setaTxt, instrucaoTxt, detalheTxt;
    TextView resumoTxt;
    double velocidadeKmh = 0;
    Rede.Posto postoCache = null;
    String postoChave = "";
    boolean buscandoPosto = false;
    boolean chegadaAvisada = false;
    LinearLayout cartaoInstrucao;
    Button btnViagem, btnCamera, btnRetomar, btnSeguirFlutuante, btnAlternativas,
        btnPip;
    View topoView, inferiorView, flutuantesView;
    java.util.List<Plano.RotaAtual> alternativasCache = new java.util.ArrayList<>();
    boolean avisoFonteMostrado = false;
    boolean fotoPainelAoIniciar = false;
    SharedPreferences prefs;
    Handler handler = new Handler(Looper.getMainLooper());
    final ExecutorService rede = Executors.newSingleThreadExecutor();
    long inicioViagem = 0;
    boolean viajando = false;
    boolean calculando = false;
    boolean aguardandoGpsParaCalcular = false;
    int geracaoCalculo = 0; // invalida callbacks de cálculo antigo (v0.12)
    LocationManager gpsManager;
    LocationListener gpsOuvinte;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = Plano.prefs(this);

        FrameLayout root = new FrameLayout(this);
        mapa = new MapaView(this);
        mapa.setLayoutParams(new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(mapa);
        mapa.setOuvinte((seguindo, visaoGeral) -> atualizarCamera());
        mapa.setRota(Plano.rotaAtual(this));

        // ---- barra de rota (topo): Partida e Destino, retos e tocáveis ----
        LinearLayout barra = new LinearLayout(this);
        topoView = barra;
        barra.setOrientation(LinearLayout.VERTICAL);
        barra.setBackground(Ui.cartao(this));
        barra.setElevation(Ui.dp(this, 8));
        barra.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        FrameLayout.LayoutParams lpBarra = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lpBarra.setMargins(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), 0);
        lpBarra.gravity = Gravity.TOP;
        barra.setLayoutParams(lpBarra);

        // Partida (padrão: minha posição) + botão de usar a posição atual
        LinearLayout linhaPartida = linhaCampo("📍", "PARTIDA");
        partidaTxt = (TextView) ((LinearLayout) linhaPartida.getChildAt(1)).getChildAt(1);
        Button btnPosicao = botaoAcaoBarra("◎", "Usar minha posição atual como partida");
        btnPosicao.setOnClickListener(v -> usarPosicaoAtual());
        linhaPartida.addView(btnPosicao);
        linhaPartida.setOnClickListener(v -> abrirBusca("origem"));
        barra.addView(linhaPartida);

        // Divisor com o botão de inverter alinhado à direita
        LinearLayout linhaDivisor = new LinearLayout(this);
        linhaDivisor.setOrientation(LinearLayout.HORIZONTAL);
        linhaDivisor.setGravity(Gravity.CENTER_VERTICAL);
        View divisor = new View(this);
        divisor.setBackgroundColor(Ui.CINZA_FUNDO);
        LinearLayout.LayoutParams lpDivisor = new LinearLayout.LayoutParams(
            0, Ui.dp(this, 1), 1f);
        lpDivisor.setMargins(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        divisor.setLayoutParams(lpDivisor);
        linhaDivisor.addView(divisor);
        Button btnInverter = botaoAcaoBarra("⇅", "Inverter partida e destino");
        btnInverter.setOnClickListener(v -> inverter());
        linhaDivisor.addView(btnInverter);
        barra.addView(linhaDivisor);

        // Destino + botão de limpar só o destino
        LinearLayout linhaDestino = linhaCampo("🏁", "DESTINO");
        destinoTxt = (TextView) ((LinearLayout) linhaDestino.getChildAt(1)).getChildAt(1);
        Button btnLimpar = botaoAcaoBarra("✕", "Limpar destino");
        btnLimpar.setOnClickListener(v -> limparDestino());
        linhaDestino.addView(btnLimpar);
        linhaDestino.setOnClickListener(v -> abrirBusca("destino"));
        barra.addView(linhaDestino);
        root.addView(barra);

        // ---- instrução de curva: só com a viagem ativa ----
        cartaoInstrucao = new LinearLayout(this);
        cartaoInstrucao.setOrientation(LinearLayout.HORIZONTAL);
        cartaoInstrucao.setBackground(Ui.fundoArredondado(Ui.ESCURO, 18, this));
        cartaoInstrucao.setElevation(Ui.dp(this, 8));
        cartaoInstrucao.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        FrameLayout.LayoutParams lpInst = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lpInst.setMargins(Ui.dp(this, 12), Ui.dp(this, 196), Ui.dp(this, 12), 0);
        lpInst.gravity = Gravity.TOP;
        cartaoInstrucao.setLayoutParams(lpInst);
        cartaoInstrucao.setVisibility(View.GONE);
        setaTxt = Ui.txt(this, "⬆", 38, true, Color.WHITE);
        setaTxt.setGravity(Gravity.CENTER);
        setaTxt.setMinWidth(Ui.dp(this, 64));
        cartaoInstrucao.addView(setaTxt);
        LinearLayout colunaInst = new LinearLayout(this);
        colunaInst.setOrientation(LinearLayout.VERTICAL);
        colunaInst.setLayoutParams(new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        instrucaoTxt = Ui.txt(this, "", 23, true, Color.WHITE);
        detalheTxt = Ui.txt(this, "", 16, false, Color.WHITE);
        colunaInst.addView(instrucaoTxt);
        colunaInst.addView(detalheTxt);
        cartaoInstrucao.addView(colunaInst);
        root.addView(cartaoInstrucao);

        // ---- retomar acompanhamento (ao arrastar o mapa) ----
        btnRetomar = Ui.botao(this, "📍 Retomar", Ui.LARANJA_VIVO, Color.WHITE, 17);
        FrameLayout.LayoutParams lpRetomar = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lpRetomar.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lpRetomar.setMargins(0, Ui.dp(this, 196), 0, 0);
        btnRetomar.setLayoutParams(lpRetomar);
        btnRetomar.setElevation(Ui.dp(this, 8));
        btnRetomar.setVisibility(View.GONE);
        btnRetomar.setOnClickListener(v -> seguirPosicao());
        root.addView(btnRetomar);

        // ---- flutuantes à direita: zoom + centralizar/seguir ----
        LinearLayout flutuantes = new LinearLayout(this);
        flutuantesView = flutuantes;
        flutuantes.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams lpFlut = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lpFlut.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        lpFlut.setMargins(0, 0, Ui.dp(this, 12), Ui.dp(this, 40));
        flutuantes.setLayoutParams(lpFlut);
        btnSeguirFlutuante = Ui.botaoFlutuante(this, "◎");
        btnSeguirFlutuante.setContentDescription("Centralizar e seguir minha posição");
        btnSeguirFlutuante.setOnClickListener(v -> seguirPosicao());
        btnPip = Ui.botaoFlutuante(this, "⧉");
        btnPip.setContentDescription("Janelinha flutuante (PiP)");
        btnPip.setVisibility(View.GONE);
        btnPip.setOnClickListener(v -> entrarPip());
        flutuantes.addView(btnSeguirFlutuante);
        flutuantes.addView(btnPip);
        root.addView(flutuantes);

        // ---- cartão inferior compacto + abas ----
        LinearLayout inferior = new LinearLayout(this);
        inferiorView = inferior;
        inferior.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams lpInf = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lpInf.gravity = Gravity.BOTTOM;
        inferior.setLayoutParams(lpInf);

        LinearLayout cartao = new LinearLayout(this);
        cartao.setOrientation(LinearLayout.VERTICAL);
        cartao.setBackground(Ui.cartao(this));
        cartao.setElevation(Ui.dp(this, 8));
        cartao.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        LinearLayout.LayoutParams lpCartao = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpCartao.setMargins(Ui.dp(this, 12), 0, Ui.dp(this, 12), Ui.dp(this, 10));
        cartao.setLayoutParams(lpCartao);

        resumoTxt = Ui.txt(this, "", 22, true, Ui.TEXTO);
        cartao.addView(resumoTxt);

        LinearLayout linhaAcoes = new LinearLayout(this);
        linhaAcoes.setOrientation(LinearLayout.HORIZONTAL);
        linhaAcoes.setPadding(0, Ui.dp(this, 10), 0, 0);
        btnViagem = Ui.botao(this, "▶️ Iniciar", Ui.LARANJA_VIVO, Color.WHITE, 19);
        btnViagem.setLayoutParams(new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f));
        btnViagem.setOnClickListener(v -> alternarViagem());
        btnAlternativas = Ui.botao(this, "Rotas", Ui.CINZA_FUNDO, Ui.TEXTO, 17);
        LinearLayout.LayoutParams lpAlt = new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f);
        lpAlt.setMargins(Ui.dp(this, 10), 0, 0, 0);
        btnAlternativas.setLayoutParams(lpAlt);
        btnAlternativas.setOnClickListener(v -> {
            if (alternativasCache.size() > 1) mostrarAlternativas(alternativasCache);
            else recalcularRota();
        });
        btnCamera = Ui.botao(this, "🧭", Ui.ESCURO, Color.WHITE, 19);
        btnCamera.setContentDescription("Ver rota toda ou seguir posição");
        LinearLayout.LayoutParams lpCamera = new LinearLayout.LayoutParams(
            Ui.dp(this, 62), LinearLayout.LayoutParams.WRAP_CONTENT);
        lpCamera.setMargins(Ui.dp(this, 10), 0, 0, 0);
        btnCamera.setLayoutParams(lpCamera);
        btnCamera.setOnClickListener(v -> {
            if (mapa.estaSeguindo()) mapa.centralizarRota();
            else seguirPosicao();
            atualizarCamera();
        });
        linhaAcoes.addView(btnViagem);
        linhaAcoes.addView(btnAlternativas);
        linhaAcoes.addView(btnCamera);
        cartao.addView(linhaAcoes);
        inferior.addView(cartao);
        inferior.addView(Ui.barraAbas(this, 0));
        root.addView(inferior);

        setContentView(root);
        atualizarCamera();
        atualizarInfo();
        iniciarGps();
    }

    /** Janelinha flutuante (PiP) com mapa e próxima instrução. */
    void entrarPip() {
        try {
            android.app.PictureInPictureParams params =
                new android.app.PictureInPictureParams.Builder()
                    .setAspectRatio(new android.util.Rational(16, 10))
                    .build();
            if (!enterPictureInPictureMode(params)) {
                Toast.makeText(this, "PiP não disponível neste aparelho.",
                    Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, "PiP não disponível neste aparelho.",
                Toast.LENGTH_SHORT).show();
        }
    }

    @Override public void onPictureInPictureModeChanged(
            boolean emPip, android.content.res.Configuration novaConfig) {
        super.onPictureInPictureModeChanged(emPip, novaConfig);
        int vis = emPip ? View.GONE : View.VISIBLE;
        if (topoView != null) topoView.setVisibility(vis);
        if (inferiorView != null) inferiorView.setVisibility(vis);
        if (flutuantesView != null) flutuantesView.setVisibility(vis);
        // em PiP ficam só o mapa e a próxima instrução
        if (cartaoInstrucao != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams)
                cartaoInstrucao.getLayoutParams();
            lp.setMargins(Ui.dp(this, 12), Ui.dp(this, emPip ? 12 : 196),
                Ui.dp(this, 12), 0);
            cartaoInstrucao.setLayoutParams(lp);
            if (emPip) cartaoInstrucao.setVisibility(View.VISIBLE);
        }
        if (!emPip) atualizarInfo();
    }

    @Override protected void onResume() {
        super.onResume();
        mapa.setRota(Plano.rotaAtual(this));
        // rota antiga sem lugar real: recalcula as paradas sozinho
        Plano.recalcularParadasSePreciso(this, () -> {
            mapa.setRota(Plano.rotaAtual(this));
            atualizarInfo();
        });
        if (prefs.getBoolean("selecaoPendente", false)) {
            prefs.edit().putBoolean("selecaoPendente", false).apply();
            recalcularRota();
        }
        atualizarInfo();
    }

    @Override protected void onDestroy() {
        geracaoCalculo++;
        viajando = false;
        handler.removeCallbacksAndMessages(null);
        if (gpsManager != null && gpsOuvinte != null) {
            try { gpsManager.removeUpdates(gpsOuvinte); } catch (Exception e) {}
        }
        rede.shutdownNow();
        super.onDestroy();
    }

    // ---- busca / inverter / limpar ----
    void abrirBusca(String campo) {
        Intent intent = new Intent(this, BuscaActivity.class);
        intent.putExtra("campo", campo);
        if (mapa.gpsLat() != null) {
            intent.putExtra("gpsLat", mapa.gpsLat());
            intent.putExtra("gpsLon", mapa.gpsLon());
        }
        startActivity(intent);
    }

    /** Linha reta de campo da barra: ícone + rótulo/valor, tocável inteira. */
    LinearLayout linhaCampo(String icone, String rotulo) {
        LinearLayout linha = new LinearLayout(this);
        linha.setOrientation(LinearLayout.HORIZONTAL);
        linha.setGravity(Gravity.CENTER_VERTICAL);
        linha.setBackground(Ui.fundoArredondado(Ui.CINZA_FUNDO, 14, this));
        linha.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        linha.setMinimumHeight(Ui.dp(this, 56));
        linha.setClickable(true);
        linha.setFocusable(true);
        linha.setContentDescription(rotulo.equals("PARTIDA")
            ? "Partida. Toque para buscar de onde você sai."
            : "Destino. Toque para buscar para onde você vai.");
        TextView iconeTxt = Ui.txt(this, icone, 20, true, Ui.TEXTO);
        iconeTxt.setGravity(Gravity.CENTER);
        iconeTxt.setMinWidth(Ui.dp(this, 34));
        linha.addView(iconeTxt);
        LinearLayout coluna = new LinearLayout(this);
        coluna.setOrientation(LinearLayout.VERTICAL);
        coluna.setLayoutParams(new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        coluna.addView(Ui.txt(this, rotulo, 12, true, Ui.MUTED));
        TextView valor = Ui.txt(this, "", 18, true, Ui.TEXTO);
        valor.setMaxLines(1);
        valor.setEllipsize(android.text.TextUtils.TruncateAt.END);
        coluna.addView(valor);
        linha.addView(coluna);
        return linha;
    }

    /** Botão quadrado e alinhado das ações da barra de rota. */
    Button botaoAcaoBarra(String simbolo, String descricao) {
        Button btn = Ui.botao(this, simbolo, Color.WHITE, Ui.TEXTO, 20);
        btn.setContentDescription(descricao);
        btn.setPadding(0, 0, 0, 0);
        btn.setMinHeight(Ui.dp(this, 44));
        btn.setLayoutParams(new LinearLayout.LayoutParams(
            Ui.dp(this, 48), Ui.dp(this, 44)));
        return btn;
    }

    /** Partida = posição atual do GPS; recalcula se já há destino. */
    void usarPosicaoAtual() {
        prefs.edit()
            .putString("selOrigemNome", "Minha posição")
            .putString("selOrigemEndereco", "")
            .putBoolean("selOrigemEhPosicao", true)
            .apply();
        Object[] lugares = lugaresVigentes();
        boolean temDestino = lugares[3] != null
            && !((String) lugares[3]).isEmpty();
        if (mapa.gpsLat() == null) {
            aguardandoGpsParaCalcular = temDestino;
            Toast.makeText(this,
                "Partida: minha posição. Aguardando o GPS localizar…",
                Toast.LENGTH_LONG).show();
            atualizarInfo();
            return;
        }
        Toast.makeText(this, "Partida: minha posição atual.",
            Toast.LENGTH_SHORT).show();
        if (temDestino) recalcularRota();
        else atualizarInfo();
    }

    /** Limpa só o destino (e a rota dele); a partida fica como está. */
    void limparDestino() {
        Plano.RotaAtual rota = Plano.rotaAtual(this);
        Object[] lugares = lugaresVigentes();
        boolean temDestino = lugares[3] != null
            && !((String) lugares[3]).isEmpty();
        if (!temDestino && rota.vazia()) {
            Toast.makeText(this, "Nenhum destino para limpar.",
                Toast.LENGTH_SHORT).show();
            return;
        }
        // preserva a partida vigente antes de apagar a rota
        SharedPreferences.Editor ed = prefs.edit();
        if (prefs.getString("selOrigemNome", null) == null && !rota.vazia()) {
            ed.putString("selOrigemNome", rota.origemNome)
              .putString("selOrigemEndereco", rota.origemEndereco)
              .putString("selOrigemLat", String.valueOf(rota.origemLat))
              .putString("selOrigemLon", String.valueOf(rota.origemLon))
              .putBoolean("selOrigemEhPosicao",
                  rota.origemNome.equals("Minha posição"));
        }
        ed.remove("selDestinoNome").remove("selDestinoEndereco")
          .remove("selDestinoLat").remove("selDestinoLon")
          .putBoolean("selecaoPendente", false).apply();
        viajando = false;
        geracaoCalculo++;
        calculando = false;
        aguardandoGpsParaCalcular = false;
        alternativasCache.clear();
        cartaoInstrucao.setVisibility(View.GONE);
        btnPip.setVisibility(View.GONE);
        btnViagem.setText("▶️ Iniciar");
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Plano.limparRota(this);
        mapa.setRota(Plano.rotaAtual(this));
        atualizarInfo();
        Toast.makeText(this, "Destino limpo. Toque em Destino para escolher outro.",
            Toast.LENGTH_SHORT).show();
    }

    /**
     * "Como está o tanque?" — edição rápida do nível, sem ir à tela Carro.
     * Ao salvar, autonomia e aviso de posto se atualizam na hora.
     */
    void perguntarTanque(boolean aoIniciar) {
        String[] opcoes = {"Cheio (100%)", "3/4 (75%)", "Metade (50%)",
            "1/4 (25%)", "Reserva (10%)"};
        int[] valores = {100, 75, 50, 25, 10};
        int atual = Plano.nivelTanque(prefs);
        int marcado = 0;
        for (int i = 0; i < valores.length; i++) {
            if (Math.abs(valores[i] - atual) < Math.abs(valores[marcado] - atual)) {
                marcado = i;
            }
        }
        final int[] escolhido = {valores[marcado]};
        Plano.RotaAtual rota = Plano.rotaAtual(this);
        String mensagem = "Nível salvo: " + atual + "% ("
            + Plano.idadeNivel(prefs) + "), autonomia estimada de "
            + Math.round(Plano.autonomiaSaidaKm(prefs)) + " km"
            + (rota.vazia() ? "."
                : " para uma rota de " + Plano.formatarDistancia(rota.distanciaKm) + ".")
            + "\n\nComo está o tanque agora?";
        new AlertDialog.Builder(this)
            .setTitle("⛽ Como está o tanque?")
            .setMessage(mensagem)
            .setSingleChoiceItems(opcoes, marcado,
                (d, qual) -> escolhido[0] = valores[qual])
            .setPositiveButton(aoIniciar ? "Salvar e iniciar" : "Salvar", (d, w) -> {
                Plano.definirNivel(prefs, escolhido[0]);
                postoChave = ""; // reavalia o posto com o nível novo
                atualizarInfo();
                if (aoIniciar) iniciarViagemDeFato();
            })
            .setNegativeButton(aoIniciar ? "Iniciar assim mesmo" : "Agora não",
                (d, w) -> { if (aoIniciar) iniciarViagemDeFato(); })
            .setNeutralButton("📷 Foto do painel", (d, w) -> {
                fotoPainelAoIniciar = aoIniciar;
                Intent camera = new Intent(
                    android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
                try {
                    startActivityForResult(camera, 77);
                } catch (Exception e) {
                    Toast.makeText(this, "Câmera não disponível neste aparelho.",
                        Toast.LENGTH_SHORT).show();
                    perguntarTanque(aoIniciar);
                }
            })
            .show();
    }

    @Override protected void onActivityResult(int codigo, int resultado,
                                                Intent dados) {
        super.onActivityResult(codigo, resultado, dados);
        if (codigo != 77) return;
        if (resultado != RESULT_OK) {
            Toast.makeText(this, "Foto cancelada.", Toast.LENGTH_SHORT).show();
            if (fotoPainelAoIniciar) perguntarTanque(true);
            return;
        }
        // Sem leitura automática nesta versão: nunca afirmar o que não leu.
        // A foto serve de referência; quem confirma o nível é a pessoa.
        String[] opcoes = {"Cheio (100%)", "3/4 (75%)", "Metade (50%)",
            "1/4 (25%)", "Reserva (10%)"};
        int[] valores = {100, 75, 50, 25, 10};
        AlertDialog.Builder dialogo = new AlertDialog.Builder(this)
            .setTitle("⛽ Confira o marcador")
            .setMessage("Não li o painel automaticamente. "
                + "Olhando a foto, como está o tanque?")
            .setItems(opcoes, (d, qual) -> {
                Plano.definirNivel(prefs, valores[qual]);
                postoChave = "";
                atualizarInfo();
                Toast.makeText(this, "Tanque atualizado: " + valores[qual] + "%",
                    Toast.LENGTH_SHORT).show();
                if (fotoPainelAoIniciar) iniciarViagemDeFato();
            })
            .setNegativeButton("Cancelar", (d, w) -> {
                if (fotoPainelAoIniciar) perguntarTanque(true);
            });
        // mostra a miniatura que a câmera devolveu, para conferir de verdade
        if (dados != null && dados.getExtras() != null
                && dados.getExtras().get("data") instanceof android.graphics.Bitmap) {
            android.widget.ImageView foto = new android.widget.ImageView(this);
            foto.setImageBitmap((android.graphics.Bitmap) dados.getExtras().get("data"));
            foto.setAdjustViewBounds(true);
            foto.setMaxHeight(Ui.dp(this, 220));
            dialogo.setView(foto);
        }
        dialogo.show();
    }

    /** Busca posto próximo em segundo plano, só quando faz sentido avisar. */
    void talvezBuscarPosto(Plano.RotaAtual rota, double kmAtual, double kmRestantes) {
        boolean precisa = !rota.vazia()
            && (Plano.tanqueBaixo(prefs, kmRestantes)
                || Plano.tanqueDesatualizado(prefs));
        if (!precisa) return;
        String chave = rota.origemNome + ">" + rota.destinoNome
            + "|" + Plano.nivelTanque(prefs);
        if (chave.equals(postoChave)) {
            mostrarPosto();
            return;
        }
        if (buscandoPosto) return;
        buscandoPosto = true;
        rede.execute(() -> {
            Rede.Posto posto = Rede.postoProximo(rota, kmAtual);
            handler.post(() -> {
                buscandoPosto = false;
                postoCache = posto;
                postoChave = chave;
                mostrarPosto();
            });
        });
    }

    /** Posto próximo como toast passageiro, uma vez por rota/nível. */
    void mostrarPosto() {
        Plano.RotaAtual rota = Plano.rotaAtual(this);
        if (rota.vazia()
                || !(Plano.tanqueBaixo(prefs, rota.distanciaKm)
                    || Plano.tanqueDesatualizado(prefs))) {
            return;
        }
        String texto = postoCache == null
            ? "⛽ Não achei posto mapeado perto desta rota — fique de olho na reserva."
            : "⛽ Posto próximo: " + postoCache.nome
                + (postoCache.cidade.isEmpty() ? "" : " (" + postoCache.cidade + ")")
                + " a " + Plano.formatarDistancia(postoCache.distanciaKm)
                + " daqui · km " + Math.round(postoCache.kmNaRota) + " da rota"
                + (postoCache.desvioKm > 0.05
                    ? ", desvio de " + Plano.formatarDistancia(postoCache.desvioKm)
                    : ", na beira da estrada");
        Toast.makeText(this, texto, Toast.LENGTH_LONG).show();
    }

    /** Origem/destino vigentes: seleção da busca ou rota atual. */
    Object[] lugaresVigentes() {
        Plano.RotaAtual rota = Plano.rotaAtual(this);
        String oNome = prefs.getString("selOrigemNome", null);
        String dNome = prefs.getString("selDestinoNome", null);
        boolean oPosicao = prefs.getBoolean("selOrigemEhPosicao", false);
        double oLat = oNome != null
            ? Plano.numero(prefs.getString("selOrigemLat", "0"), 0) : rota.origemLat;
        double oLon = oNome != null
            ? Plano.numero(prefs.getString("selOrigemLon", "0"), 0) : rota.origemLon;
        if (oNome == null) oNome = rota.vazia() ? "Minha posição" : rota.origemNome;
        if (oPosicao) {
            if (mapa.gpsLat() != null) { oLat = mapa.gpsLat(); oLon = mapa.gpsLon(); }
            else { oLat = 0; oLon = 0; } // sem GPS: aguarda, não usa origem velha
        }
        double dLat = dNome != null
            ? Plano.numero(prefs.getString("selDestinoLat", "0"), 0) : rota.destinoLat;
        double dLon = dNome != null
            ? Plano.numero(prefs.getString("selDestinoLon", "0"), 0) : rota.destinoLon;
        if (dNome == null) dNome = rota.destinoNome;
        String oEndereco = prefs.getString("selOrigemEndereco", null);
        if (oEndereco == null) oEndereco = rota.origemEndereco;
        if (oPosicao) oEndereco = "";
        String dEndereco = prefs.getString("selDestinoEndereco", null);
        if (dEndereco == null) dEndereco = rota.destinoEndereco;
        return new Object[]{oNome, oLat, oLon, dNome, dLat, dLon,
            oEndereco, dEndereco};
    }

    Rede.Preferencias preferenciasRota() {
        Rede.Preferencias pref = new Rede.Preferencias();
        pref.evitarTerra = Plano.evitarTerra(prefs);
        pref.evitarPedagio = Plano.evitarPedagio(prefs);
        pref.evitarBalsa = Plano.evitarBalsa(prefs);
        pref.preferirViaPrincipal = Plano.preferirViaPrincipal(prefs);
        pref.tomtomKey = prefs.getString("tomtomKey", "");
        return pref;
    }

    void recalcularRota() {
        Object[] lugares = lugaresVigentes();
        String oNome = (String) lugares[0], dNome = (String) lugares[3];
        double oLat = (Double) lugares[1], oLon = (Double) lugares[2];
        double dLat = (Double) lugares[4], dLon = (Double) lugares[5];
        if (dNome == null || dNome.isEmpty() || (dLat == 0 && dLon == 0)) {
            atualizarInfo();
            return;
        }
        if (oLat == 0 && oLon == 0) {
            aguardandoGpsParaCalcular = true;
            Toast.makeText(this,
                "Ainda sem sua posição do GPS. Aguarde localizar ou busque a saída.",
                Toast.LENGTH_LONG).show();
            atualizarInfo();
            return;
        }
        // nova escolha durante cálculo não é descartada: gera geração
        // nova e o resultado antigo é ignorado ao voltar (v0.12)
        final int minhaGeracao = ++geracaoCalculo;
        calculando = true;
        resumoTxt.setText("Calculando rotas…");
        Rede.Preferencias pref = preferenciasRota();
        rede.execute(() -> {
            try {
                java.util.List<Plano.RotaAtual> rotas = Rede.calcularRotas(
                    oNome, (String) lugares[6], oLat, oLon,
                    dNome, (String) lugares[7], dLat, dLon, pref);
                String avisoFonte = Rede.ultimoAvisoFonte;
                handler.post(() -> {
                    if (minhaGeracao != geracaoCalculo
                            || isFinishing() || isDestroyed()) return;
                    calculando = false;
                    alternativasCache = rotas;
                    escolherRota(rotas.get(0), false);
                    if (!avisoFonte.isEmpty()) {
                        Toast.makeText(this, avisoFonte, Toast.LENGTH_SHORT).show();
                    } else if (pref.tomtomKey == null || pref.tomtomKey.isEmpty()) {
                        if (!avisoFonteMostrado) {
                            avisoFonteMostrado = true;
                            Toast.makeText(this,
                                "Sem chave TomTom: usando mapa aberto.",
                                Toast.LENGTH_SHORT).show();
                        }
                    }
                    if (rotas.size() > 1) {
                        mostrarAlternativas(rotas);
                    } else {
                        Toast.makeText(this, "Rota pronta: "
                            + Plano.formatarDuracao(rotas.get(0).duracaoHoras)
                            + " · " + Plano.formatarDistancia(rotas.get(0).distanciaKm),
                            Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                handler.post(() -> {
                    if (minhaGeracao != geracaoCalculo
                            || isFinishing() || isDestroyed()) return;
                    calculando = false;
                    atualizarInfo();
                    new AlertDialog.Builder(this)
                        .setTitle("Não deu para calcular agora")
                        .setMessage(e instanceof Rede.Erro ? e.getMessage()
                            : "Erro inesperado ao calcular. A rota guardada "
                                + "continua valendo; tente de novo.")
                        .setPositiveButton("Entendi", null).show();
                });
            }
        });
    }

    /** Salva a rota escolhida e monta as paradas em segundo plano. */
    void escolherRota(Plano.RotaAtual rota, boolean avisar) {
        Plano.salvarRota(this, rota);
        mapa.setRota(rota);
        mapa.centralizarRota();
        atualizarCamera();
        atualizarInfo();
        if (avisar) {
            Toast.makeText(this, "Rota escolhida: "
                + Plano.formatarDuracao(rota.duracaoHoras) + " · "
                + Plano.formatarDistancia(rota.distanciaKm),
                Toast.LENGTH_SHORT).show();
        }
        if (rota.longa()) {
            rede.execute(() -> {
                Rede.finalizarRota(rota);
                handler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (Plano.rotaAtual(this) != rota) return; // já trocou
                    Plano.salvarRota(this, rota);
                    mapa.setRota(rota);
                    atualizarInfo();
                });
            });
        }
    }

    /** Alternativas estilo Waze: tempo, distância, via e avisos. */
    void mostrarAlternativas(java.util.List<Plano.RotaAtual> rotas) {
        Dialog dialogo = new Dialog(this);
        dialogo.requestWindowFeature(Window.FEATURE_NO_TITLE);
        ScrollView scroll = new ScrollView(this);
        LinearLayout coluna = new LinearLayout(this);
        coluna.setOrientation(LinearLayout.VERTICAL);
        coluna.setBackground(Ui.fundoArredondado(Color.WHITE, 24, this));
        coluna.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
            Ui.dp(this, 18), Ui.dp(this, 18));
        coluna.addView(Ui.txt(this, "Escolha a rota", 22, true, Ui.TEXTO));
        coluna.addView(espaco(10));
        double menorDistancia = Double.MAX_VALUE;
        for (Plano.RotaAtual r : rotas) {
            menorDistancia = Math.min(menorDistancia, r.distanciaKm);
        }
        for (int i = 0; i < rotas.size(); i++) {
            Plano.RotaAtual rota = rotas.get(i);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(i == 0 ? Ui.cartaoAviso(this) : Ui.cartao(this));
            card.setPadding(Ui.dp(this, 16), Ui.dp(this, 14),
                Ui.dp(this, 16), Ui.dp(this, 14));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
            card.setLayoutParams(lp);
            String selo = i == 0 ? "⭐ Recomendada"
                : rota.distanciaKm == menorDistancia ? "Mais curta" : "Alternativa";
            card.addView(Ui.txt(this, selo, 14, true, Ui.LARANJA));
            card.addView(Ui.txt(this,
                Plano.formatarDuracao(rota.duracaoHoras) + " · "
                    + Plano.formatarDistancia(rota.distanciaKm)
                    + " · chegada " + Plano.chegadaEstimada(rota.duracaoHoras),
                21, true, Ui.TEXTO));
            if (!rota.viaResumo.isEmpty()) {
                card.addView(Ui.txt(this, "🛣️ " + rota.viaResumo,
                    15, false, Ui.MUTED));
            }
            String avisos = Rede.avisosCurtos(rota);
            card.addView(Ui.txt(this, avisos, 15, true,
                avisos.contains("⚠️") || avisos.contains("💰")
                    || avisos.contains("⛴️") ? Ui.PERIGO : Ui.VERDE));
            if (!rota.avisoRota.isEmpty()
                    && (rota.encaixeOrigemM > 50 || rota.encaixeDestinoM > 50)) {
                card.addView(Ui.txt(this, rota.avisoRota, 14, false, Ui.PERIGO));
            }
            card.setOnClickListener(v -> {
                dialogo.dismiss();
                escolherRota(rota, true);
            });
            coluna.addView(card);
        }
        coluna.addView(espaco(8));
        coluna.addView(Ui.txt(this,
            "⚠️ Obedeça à sinalização da rua acima de qualquer instrução. "
                + "Sentido das vias e restrições podem ter mudado.",
            14, true, Ui.PERIGO));
        scroll.addView(coluna);
        dialogo.setContentView(scroll);
        Window janela = dialogo.getWindow();
        if (janela != null) {
            janela.setGravity(Gravity.BOTTOM);
            janela.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT);
            janela.setBackgroundDrawableResource(android.R.color.transparent);
        }
        dialogo.show();
    }

    View espaco(int altura) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, Ui.dp(this, altura)));
        return v;
    }

    void inverter() {
        Plano.RotaAtual rota = Plano.rotaAtual(this);
        Object[] lugares = lugaresVigentes();
        String oNome = (String) lugares[0], dNome = (String) lugares[3];
        if (dNome == null || dNome.isEmpty()) {
            Toast.makeText(this, "Escolha um destino primeiro para inverter.",
                Toast.LENGTH_SHORT).show();
            return;
        }
        if (((Double) lugares[1]) == 0 && ((Double) lugares[2]) == 0) {
            Toast.makeText(this,
                "Ainda sem sua posição do GPS para inverter. Aguarde localizar.",
                Toast.LENGTH_LONG).show();
            return;
        }
        prefs.edit()
            .putString("selOrigemNome", dNome)
            .putString("selOrigemEndereco", (String) lugares[7])
            .putString("selOrigemLat", String.valueOf(lugares[4]))
            .putString("selOrigemLon", String.valueOf(lugares[5]))
            .putBoolean("selOrigemEhPosicao", false)
            .putString("selDestinoNome", oNome)
            .putString("selDestinoEndereco", (String) lugares[6])
            .putString("selDestinoLat", String.valueOf(lugares[1]))
            .putString("selDestinoLon", String.valueOf(lugares[2]))
            .apply();
        recalcularRota();
    }

    void seguirPosicao() {
        if (!mapa.seguirGps()) {
            Toast.makeText(this, "Ainda sem posição do GPS. Aguarde alguns segundos.",
                Toast.LENGTH_LONG).show();
        }
        atualizarCamera();
    }

    // ---- câmera ----
    void atualizarCamera() {
        boolean seguindo = mapa.estaSeguindo();
        btnRetomar.setVisibility(viajando && !seguindo ? View.VISIBLE : View.GONE);
        btnCamera.setText(seguindo ? "🧭" : "📍");
        btnSeguirFlutuante.setBackground(Ui.fundoArredondado(
            seguindo ? Ui.LARANJA_VIVO : Ui.ESCURO, 28, this));
    }

    // ---- textos: só o essencial ----
    void atualizarInfo() {
        Plano.RotaAtual rota = Plano.rotaAtual(this);
        Object[] lugares = lugaresVigentes();
        partidaTxt.setText((String) lugares[0]);
        destinoTxt.setText(lugares[3] == null || ((String) lugares[3]).isEmpty()
            ? "Para onde?"
            : (String) lugares[3]);

        if (calculando) return;

        if (rota.vazia()) {
            resumoTxt.setText("Sem rota");
            cartaoInstrucao.setVisibility(View.GONE);
            return;
        }

        MapaView.Info info = mapa.info();
        double kmRestantes = info.temGps && viajando
            ? info.kmRestantes : rota.distanciaKm;
        double horasRestantes = kmRestantes / rota.velMedia();
        resumoTxt.setText(Plano.formatarDuracao(horasRestantes)
            + " · " + Plano.formatarDistancia(kmRestantes)
            + " · chegada " + Plano.chegadaEstimada(horasRestantes));

        Plano.Ponto proxima = Plano.proximaParada(rota, viajando ? info.kmNaRota : 0);
        talvezBuscarPosto(rota, viajando ? info.kmNaRota : 0, kmRestantes);

        // instrução de curva só em viagem ativa
        cartaoInstrucao.setVisibility(viajando ? View.VISIBLE : View.GONE);
        if (viajando) {
            if (info.temGps) {
                setaTxt.setText(info.seta);
                instrucaoTxt.setText(info.instrucao);
                // tempo/distância/chegada já estão no cartão inferior:
                // aqui só próxima parada e velocidade, sem repetir
                String detalhe = proxima != null && proxima.exibivel()
                    ? "🛑 " + proxima.nome : "";
                if (velocidadeKmh >= 3) {
                    detalhe += (detalhe.isEmpty() ? "" : " · ")
                        + Math.round(velocidadeKmh) + " km/h";
                }
                if (info.metrosForaDaRota > 250) {
                    detalhe += "\n⚠️ " + Plano.formatarDistancia(info.metrosForaDaRota / 1000)
                        + " fora da rota guardada — ela não muda sozinha."
                        + (prefs.getBoolean("naoRecalcular", true) ? ""
                            : " Toque em Rotas para recalcular daqui.");
                }
                detalheTxt.setText(detalhe);
                detalheTxt.setVisibility(detalhe.isEmpty() ? View.GONE : View.VISIBLE);
            } else {
                setaTxt.setText("📡");
                instrucaoTxt.setText("Aguardando GPS…");
                detalheTxt.setVisibility(View.GONE);
            }
        }
        atualizarCamera();
    }

    void alternarViagem() {
        if (Plano.rotaAtual(this).vazia()) {
            abrirBusca("destino");
            return;
        }
        if (!viajando) {
            Plano.RotaAtual rota = Plano.rotaAtual(this);
            // longe da origem guardada? pergunta, nunca recalcula sozinho
            if (mapa.gpsLat() != null && !rota.vazia()) {
                double distOrigem = Plano.haversineKm(mapa.gpsLat(), mapa.gpsLon(),
                    rota.origemLat, rota.origemLon);
                if (distOrigem > 1.5
                        && !rota.origemNome.equals("Minha posição")) {
                    new AlertDialog.Builder(this)
                        .setTitle("Recalcular da sua posição?")
                        .setMessage("Você está a "
                            + Plano.formatarDistancia(distOrigem)
                            + " da origem guardada (" + rota.origemNome + ").\n\n"
                            + "Quer recalcular a rota da sua posição atual "
                            + "até " + rota.destinoNome + "?")
                        .setPositiveButton("Recalcular daqui", (d, w) -> {
                            prefs.edit()
                                .putString("selOrigemNome", "Minha posição")
                                .putString("selOrigemEndereco", "")
                                .putBoolean("selOrigemEhPosicao", true)
                                .putString("selDestinoNome", rota.destinoNome)
                                .putString("selDestinoEndereco", rota.destinoEndereco)
                                .putString("selDestinoLat",
                                    String.valueOf(rota.destinoLat))
                                .putString("selDestinoLon",
                                    String.valueOf(rota.destinoLon))
                                .apply();
                            recalcularRota();
                        })
                        .setNegativeButton("Manter rota guardada",
                            (d, w) -> verificarRiscoEIniciar())
                        .show();
                    return;
                }
            }
            verificarRiscoEIniciar();
        } else {
            viajando = false;
            btnPip.setVisibility(View.GONE);
            btnViagem.setText("▶️ Iniciar");
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            Toast.makeText(this, "Viagem encerrada. Bom descanso! 🏠", Toast.LENGTH_LONG).show();
        }
        atualizarInfo();
    }

    void verificarRiscoEIniciar() {
            Plano.RotaAtual escolhida = Plano.rotaAtual(this);
            boolean temVerificada = false;
            for (Plano.RotaAtual alt : alternativasCache) {
                if (alt.superficieVerificada && alt.terraKm <= 0.05) {
                    temVerificada = true; break;
                }
            }
            boolean risco = (escolhida.terraKm > 0.05 && Plano.evitarTerra(prefs))
                || (!escolhida.superficieVerificada && Plano.evitarTerra(prefs)
                    && temVerificada)
                || escolhida.encaixeOrigemM > 50 || escolhida.encaixeDestinoM > 50
                || (escolhida.pedagio && Plano.evitarPedagio(prefs))
                || (escolhida.balsa && Plano.evitarBalsa(prefs));
            if (risco) {
                new AlertDialog.Builder(this)
                    .setTitle("⚠️ Confira esta rota")
                    .setMessage((escolhida.avisoRota.isEmpty()
                        ? "⚠️ superfície não verificada no mapa" : escolhida.avisoRota)
                        + "\n\nObedeça à sinalização da rua acima de "
                        + "qualquer instrução.")
                    .setPositiveButton("Ver rotas", (d, w) -> {
                        if (alternativasCache.size() > 1) {
                            mostrarAlternativas(alternativasCache);
                        } else {
                            recalcularRota();
                        }
                    })
                    .setNegativeButton("Iniciar assim mesmo",
                        (d, w) -> talvezPerguntarTanqueEIniciar())
                    .show();
                return;
            }
            talvezPerguntarTanqueEIniciar();
    }

    void talvezPerguntarTanqueEIniciar() {
        Plano.RotaAtual rota = Plano.rotaAtual(this);
        if (Plano.tanqueDesatualizado(prefs)
                || Plano.tanqueBaixo(prefs, rota.distanciaKm)) {
            perguntarTanque(true);
        } else {
            iniciarViagemDeFato();
        }
    }

    void iniciarViagemDeFato() {
        viajando = true;
        chegadaAvisada = false;
        inicioViagem = System.currentTimeMillis();
        btnViagem.setText("🏁 Encerrar");
        btnPip.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        seguirPosicao();
        tick();
        atualizarInfo();
    }

    void tick() {
        if (!viajando || isFinishing() || isDestroyed()) return;
        atualizarInfo();
        MapaView.Info info = mapa.info();
        Plano.RotaAtual rota = Plano.rotaAtual(this);
        if (!chegadaAvisada && info.temGps && !rota.vazia()
                && info.kmRestantes < 0.08 && info.metrosForaDaRota < 200) {
            chegadaAvisada = true;
            Toast.makeText(this, "🏁 Você chegou: " + rota.destinoNome,
                Toast.LENGTH_LONG).show();
        }
        handler.postDelayed(this::tick, 1000);
    }

    // ---- GPS ----
    void iniciarGps() {
        boolean fina = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
            == PackageManager.PERMISSION_GRANTED;
        boolean aproximada = checkSelfPermission(
            Manifest.permission.ACCESS_COARSE_LOCATION)
            == PackageManager.PERMISSION_GRANTED;
        if (!fina && !aproximada) {
            requestPermissions(new String[]{
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION}, 42);
            return;
        }
        ligarGps();
    }

    @Override public void onRequestPermissionsResult(int codigo, String[] permissoes, int[] resultados) {
        super.onRequestPermissionsResult(codigo, permissoes, resultados);
        boolean alguma = false;
        if (codigo == 42) {
            for (int r : resultados) {
                if (r == PackageManager.PERMISSION_GRANTED) alguma = true;
            }
        }
        if (codigo == 42 && alguma) {
            ligarGps();
        } else if (codigo == 42) {
            Toast.makeText(this,
                "Sem permissão de GPS o mapa não acompanha você, "
                    + "mas buscar destino e ver a rota funcionam.",
                Toast.LENGTH_LONG).show();
        }
    }

    void ligarGps() {
        try {
            if (gpsOuvinte != null) return; // já ligado, sem duplicar
            LocationManager manager = (LocationManager) getSystemService(LOCATION_SERVICE);
            gpsManager = manager;
            LocationListener ouvinte = new LocationListener() {
                @Override public void onLocationChanged(Location loc) {
                    velocidadeKmh = loc.hasSpeed() ? loc.getSpeed() * 3.6 : 0;
                    Float rumo = (loc.hasBearing() && loc.hasSpeed() && loc.getSpeed() > 1.5f)
                        ? loc.getBearing() : null;
                    mapa.definirGps(loc.getLatitude(), loc.getLongitude(), loc.getAccuracy(), rumo);
                    if (aguardandoGpsParaCalcular) {
                        aguardandoGpsParaCalcular = false;
                        recalcularRota();
                    } else if (viajando) {
                        atualizarInfo();
                    }
                }
                @Override public void onProviderEnabled(String p) {}
                @Override public void onProviderDisabled(String p) {
                    if (viajando) {
                        detalheTxt.setText("📡 GPS desligado. Ligue a localização "
                            + "para o mapa seguir você.");
                    }
                }
                @Override public void onStatusChanged(String p, int st, Bundle extras) {}
            };
            gpsOuvinte = ouvinte;
            for (String provedor : new String[]{
                    LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                try {
                    Location ultima = manager.getLastKnownLocation(provedor);
                    // só posição recente e razoável; velha não vira partida
                    if (ultima != null
                            && System.currentTimeMillis() - ultima.getTime() < 120000
                            && (!ultima.hasAccuracy() || ultima.getAccuracy() <= 500)) {
                        ouvinte.onLocationChanged(ultima);
                    }
                    manager.requestLocationUpdates(provedor, 1000, 2, ouvinte);
                } catch (Exception ignorado) {}
            }
        } catch (SecurityException ignorado) {}
    }
}
