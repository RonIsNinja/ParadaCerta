package br.ronis.paradacerta;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tela de BUSCA de endereço (origem, destino ou favorito casa/trabalho):
 * rua com número, bairro, cidade ou lugar conhecido, resultados tocáveis
 * com endereço completo (OpenStreetMap/Nominatim), favoritos rápidos e
 * "minha posição atual". Sem internet, mensagem clara e nada é apagado.
 */
public class BuscaActivity extends Activity {

    String campo; // "origem", "destino", "favCasa" ou "favTrabalho"
    double gpsLat = Double.NaN, gpsLon = Double.NaN;
    int geracaoBusca = 0;
    EditText busca;
    LinearLayout resultados;
    TextView status;
    final ExecutorService rede = Executors.newSingleThreadExecutor();
    final Handler ui = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        campo = getIntent().getStringExtra("campo");
        if (campo == null) campo = "destino";
        boolean ehDestino = campo.equals("destino");
        boolean ehFavorito = campo.startsWith("fav");
        gpsLat = getIntent().getDoubleExtra("gpsLat", Double.NaN);
        gpsLon = getIntent().getDoubleExtra("gpsLon", Double.NaN);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.FUNDO);
        LinearLayout coluna = new LinearLayout(this);
        coluna.setOrientation(LinearLayout.VERTICAL);
        coluna.setPadding(Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 30));
        scroll.addView(coluna);

        coluna.addView(Ui.txt(this,
            ehFavorito ? (campo.equals("favCasa") ? "🏠 Onde é sua casa?"
                                                  : "💼 Onde é seu trabalho?")
            : ehDestino ? "🏁 Para onde você vai?" : "📍 De onde você sai?",
            27, true, Ui.LARANJA));
        coluna.addView(espaco(14));

        busca = new EditText(this);
        busca.setHint("Endereço ou lugar — ex.: Avenida Beira Mar, 1000, Fortaleza");
        busca.setTextSize(20);
        busca.setTextColor(Ui.TEXTO);
        busca.setBackground(Ui.cartao(this));
        busca.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));
        busca.setMinHeight(Ui.dp(this, 64));
        busca.setSingleLine(true);
        busca.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        busca.setOnEditorActionListener((v, acao, evento) -> {
            if (acao == EditorInfo.IME_ACTION_SEARCH) { buscar(); return true; }
            return false;
        });
        coluna.addView(busca);
        coluna.addView(espaco(10));

        Button btnBuscar = Ui.botao(this, "🔎 Buscar", Ui.LARANJA_VIVO, Color.WHITE, 20);
        btnBuscar.setLayoutParams(larguraTotal());
        btnBuscar.setOnClickListener(v -> buscar());
        coluna.addView(btnBuscar);
        coluna.addView(espaco(10));

        if (!ehDestino && !ehFavorito) {
            Button btnPosicao = Ui.botao(this, "📍 Usar minha posição atual (GPS)",
                Ui.ESCURO, Color.WHITE, 18);
            btnPosicao.setLayoutParams(larguraTotal());
            btnPosicao.setOnClickListener(v -> escolherPosicaoAtual());
            coluna.addView(btnPosicao);
            coluna.addView(espaco(10));
        }

        // favoritos rápidos: casa e trabalho, um toque e a rota calcula
        if (!ehFavorito) {
            SharedPreferences prefs = Plano.prefs(this);
            LinearLayout linhaFav = new LinearLayout(this);
            linhaFav.setOrientation(LinearLayout.HORIZONTAL);
            for (String[] fav : new String[][]{
                    {"Casa", "🏠 Casa"}, {"Trabalho", "💼 Trabalho"}}) {
                if (!Plano.temFavorito(prefs, fav[0])) continue;
                Button btn = Ui.botao(this, fav[1], Ui.ESCURO, Color.WHITE, 18);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                lp.setMargins(0, 0, Ui.dp(this, 8), 0);
                btn.setLayoutParams(lp);
                String qual = fav[0];
                btn.setOnClickListener(v -> escolher(
                    Plano.favoritoNome(prefs, qual),
                    Plano.favoritoEndereco(prefs, qual),
                    Plano.numero(prefs.getString("fav" + qual + "Lat", "0"), 0),
                    Plano.numero(prefs.getString("fav" + qual + "Lon", "0"), 0),
                    false));
                linhaFav.addView(btn);
            }
            if (linhaFav.getChildCount() > 0) {
                coluna.addView(linhaFav);
                coluna.addView(espaco(10));
            }
        }

        status = Ui.txt(this, "", 16, true, Ui.TEXTO);
        coluna.addView(status);
        coluna.addView(espaco(8));

        resultados = new LinearLayout(this);
        resultados.setOrientation(LinearLayout.VERTICAL);
        coluna.addView(resultados);

        Button voltar = Ui.botao(this, "← Voltar ao mapa", Ui.CINZA_FUNDO, Ui.TEXTO, 17);
        voltar.setLayoutParams(larguraTotal());
        voltar.setOnClickListener(v -> finish());
        coluna.addView(espaco(14));
        coluna.addView(voltar);

        setContentView(scroll);
        busca.requestFocus();
        mostrarRecentes();
        // busca enquanto digita (com pausa, respeitando o limite do Nominatim)
        busca.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence c, int i, int n, int d) {}
            public void onTextChanged(CharSequence c, int i, int n, int d) {
                geracaoBusca++;
                int minha = geracaoBusca;
                String termo = c.toString().trim();
                if (termo.length() < 3) {
                    if (termo.isEmpty()) mostrarRecentes();
                    return;
                }
                ui.postDelayed(() -> {
                    if (minha == geracaoBusca) buscar();
                }, 800);
            }
            public void afterTextChanged(Editable e) {}
        });
    }

    /** Destinos recentes com um toque, como no Waze. */
    void mostrarRecentes() {
        if (!campo.equals("destino")) return;
        java.util.List<Plano.Recente> recentes =
            Plano.recentes(Plano.prefs(this));
        if (recentes.isEmpty()) return;
        status.setText("Recentes");
        resultados.removeAllViews();
        for (Plano.Recente r : recentes) {
            resultados.addView(cartaoResultado("🕘 " + r.nome, r.endereco,
                r.lat, r.lon));
        }
    }

    LinearLayout cartaoResultado(String titulo, String detalhe,
                                 double lat, double lon) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.cartao(this));
        card.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));
        card.setMinimumHeight(Ui.dp(this, 72));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        card.setLayoutParams(lp);
        card.addView(Ui.txt(this, titulo, 20, true, Ui.TEXTO));
        String linha = detalhe == null ? "" : detalhe;
        if (!Double.isNaN(gpsLat)) {
            double dist = Plano.haversineKm(gpsLat, gpsLon, lat, lon);
            linha = (linha.isEmpty() ? "" : linha + " · ")
                + "a " + Plano.formatarDistancia(dist) + " daqui";
        }
        if (!linha.isEmpty()) card.addView(Ui.txt(this, linha, 15, false, Ui.TEXTO));
        String nome = titulo.replaceFirst("^[^ ]+ ", "");
        card.setOnClickListener(v -> escolher(nome, detalhe, lat, lon, false));
        return card;
    }

    @Override protected void onDestroy() {
        geracaoBusca++;
        ui.removeCallbacksAndMessages(null);
        rede.shutdownNow();
        super.onDestroy();
    }

    void buscar() {
        String termo = busca.getText().toString().trim();
        final int minhaGeracao = ++geracaoBusca;
        if (termo.length() < 3) {
            status.setText("Digite pelo menos 3 letras.");
            return;
        }
        status.setText("🔎 Buscando “" + termo + "”…");
        resultados.removeAllViews();
        rede.execute(() -> {
            try {
                List<Rede.Lugar> lugares = Rede.buscar(termo, gpsLat, gpsLon,
                    Plano.prefs(this).getString("tomtomKey", ""));
                if (!Rede.ultimoAvisoFonte.isEmpty()) {
                    String aviso = Rede.ultimoAvisoFonte;
                    Rede.ultimoAvisoFonte = "";
                    ui.post(() -> android.widget.Toast.makeText(this, aviso,
                        android.widget.Toast.LENGTH_SHORT).show());
                }
                ui.post(() -> {
                    if (minhaGeracao != geracaoBusca
                            || isFinishing() || isDestroyed()) return;
                    mostrar(lugares);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (minhaGeracao != geracaoBusca
                            || isFinishing() || isDestroyed()) return;
                    status.setText("⚠️ " + (e instanceof Rede.Erro
                        ? e.getMessage()
                        : "Erro inesperado na busca. Tente de novo."));
                });
            }
        });
    }

    void mostrar(List<Rede.Lugar> lugares) {
        boolean soAproximados = !lugares.isEmpty();
        for (Rede.Lugar lugar : lugares) {
            if (!lugar.aproximado) { soAproximados = false; break; }
        }
        status.setText(soAproximados
            ? "⚠️ Aproximados — confira antes de ir"
            : "");
        resultados.removeAllViews();
        for (Rede.Lugar lugar : lugares) {
            resultados.addView(cartaoResultado(
                icone(lugar.tipo) + " " + lugar.nome,
                (lugar.aproximado ? "≈ aproximado · " : "") + lugar.detalhe,
                lugar.lat, lugar.lon));
        }
    }

    String icone(String tipo) {
        switch (tipo) {
            case "house": case "residential": case "apartments": return "🏠";
            case "road": case "street": return "🛣️";
            case "city": case "town": case "village": case "municipality": return "🏙️";
            case "fuel": return "⛽";
            case "restaurant": case "fast_food": case "cafe": return "🍽️";
            case "mall": case "supermarket": case "shop": return "🛒";
            case "industrial": case "factory": return "🏭";
            case "hospital": return "🏥";
            case "school": case "university": return "🎓";
            default: return "📍";
        }
    }

    void escolherPosicaoAtual() {
        escolher("Minha posição", "", 0, 0, true);
    }

    void escolher(String nome, String endereco, double lat, double lon,
                  boolean ehPosicao) {
        SharedPreferences prefs = Plano.prefs(this);
        SharedPreferences.Editor ed = prefs.edit();
        if (campo.startsWith("fav")) {
            // definindo favorito na tela Carro: guarda e volta para lá
            String qual = campo.substring(3); // Casa ou Trabalho
            ed.putString("fav" + qual + "Nome", nome)
              .putString("fav" + qual + "Endereco", endereco)
              .putString("fav" + qual + "Lat", String.valueOf(lat))
              .putString("fav" + qual + "Lon", String.valueOf(lon))
              .apply();
            Intent intent = new Intent(this, CarroActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            startActivity(intent);
            finish();
            return;
        }
        if (campo.equals("destino")) {
            Plano.guardarRecente(prefs, nome, endereco, lat, lon);
            // partida padrão: minha posição, se ninguém escolheu outra
            if (prefs.getString("selOrigemNome", null) == null) {
                ed.putString("selOrigemNome", "Minha posição")
                  .putString("selOrigemEndereco", "")
                  .putBoolean("selOrigemEhPosicao", true);
            }
            ed.putString("selDestinoNome", nome)
              .putString("selDestinoEndereco", endereco)
              .putString("selDestinoLat", String.valueOf(lat))
              .putString("selDestinoLon", String.valueOf(lon));
        } else {
            ed.putString("selOrigemNome", nome)
              .putString("selOrigemEndereco", endereco)
              .putString("selOrigemLat", String.valueOf(lat))
              .putString("selOrigemLon", String.valueOf(lon))
              .putBoolean("selOrigemEhPosicao", ehPosicao);
        }
        ed.putBoolean("selecaoPendente", true).apply();
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        startActivity(intent);
        finish();
    }

    LinearLayout.LayoutParams larguraTotal() {
        return new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    android.view.View espaco(int altura) {
        android.view.View v = new android.view.View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, Ui.dp(this, altura)));
        return v;
    }
}
