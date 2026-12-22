package br.ronis.paradacerta;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Ajustes (v0.9): preferências de rota estilo Waze, chave gratuita
 * TomTom opcional, carro genérico (consumo/tanque editáveis, sem
 * amarrar a modelo), foto do painel com confirmação manual e favoritos.
 */
public class CarroActivity extends Activity {

    SharedPreferences prefs;
    EditText consumo, tanque;
    SeekBar nivel;
    TextView nivelTxt, resumoTxt, casaTxt, trabalhoTxt;
    Switch naoRecalcular, evitarTerra, evitarPedagio, evitarBalsa,
        preferirViaPrincipal;
    EditText tomtomKey;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = Plano.prefs(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.FUNDO);

        ScrollView scroll = new ScrollView(this);
        LinearLayout coluna = new LinearLayout(this);
        coluna.setOrientation(LinearLayout.VERTICAL);
        coluna.setPadding(Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 120));
        scroll.addView(coluna);

        coluna.addView(Ui.cabecalho(this, "⚙️ Ajustes", ""));
        coluna.addView(espaco(16));

        coluna.addView(Ui.txt(this, "Rotas", 20, true, Ui.TEXTO));
        coluna.addView(espaco(8));
        evitarTerra = interruptor(coluna, "Evitar estrada de terra/areia",
            Plano.evitarTerra(prefs));
        evitarPedagio = interruptor(coluna, "Evitar pedágio",
            Plano.evitarPedagio(prefs));
        evitarBalsa = interruptor(coluna, "Evitar balsa",
            Plano.evitarBalsa(prefs));
        preferirViaPrincipal = interruptor(coluna, "Preferir vias principais",
            Plano.preferirViaPrincipal(prefs));
        naoRecalcular = interruptor(coluna, "Não recalcular sozinho",
            prefs.getBoolean("naoRecalcular", true));
        coluna.addView(espaco(16));

        coluna.addView(Ui.txt(this, "TomTom (opcional)", 20, true, Ui.TEXTO));
        coluna.addView(Ui.txt(this,
            "Chave gratuita da sua conta TomTom. Sem chave, o app usa o mapa aberto.",
            14, false, Ui.MUTED));
        coluna.addView(espaco(8));
        tomtomKey = campo(prefs.getString("tomtomKey", ""));
        tomtomKey.setHint("Chave TomTom");
        tomtomKey.setSingleLine(true);
        coluna.addView(tomtomKey);
        coluna.addView(espaco(16));

        coluna.addView(Ui.txt(this, "Carro", 20, true, Ui.TEXTO));
        coluna.addView(espaco(8));

        Button escolherDestino = Ui.botao(this,
            "🔎 Escolher origem e destino no Mapa", Ui.ESCURO, Color.WHITE, 18);
        escolherDestino.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        escolherDestino.setOnClickListener(v -> {
            Intent intent = new Intent(this, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            startActivity(intent);
        });
        coluna.addView(escolherDestino);
        coluna.addView(espaco(16));

        // favoritos rápidos: casa e trabalho, usados na busca com 1 toque
        coluna.addView(Ui.txt(this, "⭐ Favoritos", 18, true, Ui.TEXTO));
        coluna.addView(espaco(10));
        casaTxt = botaoFavorito(coluna, "Casa", "🏠 Casa");
        coluna.addView(espaco(8));
        trabalhoTxt = botaoFavorito(coluna, "Trabalho", "💼 Trabalho");
        coluna.addView(espaco(16));

        LinearLayout linhaCarro = new LinearLayout(this);
        linhaCarro.setOrientation(LinearLayout.HORIZONTAL);
        consumo = campo(prefs.getString("consumo", "12"));
        tanque = campo(prefs.getString("tanque", "44"));
        linhaCarro.addView(colunaCampo("Consumo (km/l)", consumo));
        linhaCarro.addView(colunaCampo("Tanque (litros)", tanque));
        coluna.addView(linhaCarro);
        coluna.addView(espaco(14));

        nivelTxt = Ui.txt(this, "", 17, true, Ui.TEXTO);
        coluna.addView(nivelTxt);
        nivel = new SeekBar(this);
        nivel.setMax(100);
        nivel.setProgress(prefs.getInt("nivel", 100));
        nivel.setPadding(Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16));
        nivel.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean u) { atualizaNivel(); }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        coluna.addView(nivel);
        atualizaNivel();
        coluna.addView(espaco(10));

        Button fotoPainel = Ui.botao(this, "📷 Foto do painel",
            Ui.CINZA_FUNDO, Ui.TEXTO, 17);
        fotoPainel.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        fotoPainel.setOnClickListener(v -> {
            Intent camera = new Intent(
                android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
            try {
                startActivityForResult(camera, 77);
            } catch (Exception e) {
                Toast.makeText(this, "Câmera não disponível neste aparelho.",
                    Toast.LENGTH_SHORT).show();
            }
        });
        coluna.addView(fotoPainel);
        coluna.addView(espaco(14));

        Button salvar = Ui.botao(this, "💾 Salvar",
            Ui.LARANJA_VIVO, Color.WHITE, 18);
        salvar.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        salvar.setOnClickListener(v -> {
            salvarPrefs();
            Toast.makeText(this, "Configurações salvas ✅", Toast.LENGTH_SHORT).show();
            Intent intent = new Intent(this, ParadasActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            startActivity(intent);
        });
        coluna.addView(salvar);
        coluna.addView(espaco(16));

        coluna.addView(Ui.txt(this, "Rota atual", 18, true, Ui.TEXTO));
        resumoTxt = Ui.txt(this, "", 17, false, Ui.TEXTO);
        resumoTxt.setBackground(Ui.cartao(this));
        resumoTxt.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));
        coluna.addView(resumoTxt);
        atualizarResumo();

        root.addView(scroll);

        LinearLayout abas = Ui.barraAbas(this, 2);
        FrameLayout.LayoutParams lpAbas = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lpAbas.gravity = Gravity.BOTTOM;
        abas.setLayoutParams(lpAbas);
        root.addView(abas);

        setContentView(root);
    }

    @Override protected void onResume() {
        super.onResume();
        atualizarFavoritos();
    }

    TextView botaoFavorito(LinearLayout coluna, String qual, String rotulo) {
        Button btn = Ui.botao(this, rotulo, Ui.ESCURO, Color.WHITE, 17);
        btn.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btn.setOnClickListener(v -> {
            Intent intent = new Intent(this, BuscaActivity.class);
            intent.putExtra("campo", "fav" + qual);
            startActivity(intent);
        });
        coluna.addView(btn);
        TextView detalhe = Ui.txt(this, "", 14, false, Ui.TEXTO);
        detalhe.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), 0);
        coluna.addView(detalhe);
        return detalhe;
    }

    Switch interruptor(LinearLayout coluna, String texto, boolean ligado) {
        Switch sw = new Switch(this);
        sw.setText(texto);
        sw.setTextSize(17);
        sw.setTextColor(Ui.TEXTO);
        sw.setChecked(ligado);
        sw.setBackground(Ui.cartao(this));
        sw.setPadding(Ui.dp(this, 16), Ui.dp(this, 14),
            Ui.dp(this, 16), Ui.dp(this, 14));
        sw.setMinHeight(Ui.dp(this, 60));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        sw.setLayoutParams(lp);
        sw.setOnCheckedChangeListener((v, marcado) -> salvarPrefs());
        coluna.addView(sw);
        return sw;
    }

    @Override protected void onActivityResult(int codigo, int resultado,
                                                Intent dados) {
        super.onActivityResult(codigo, resultado, dados);
        if (codigo != 77) return;
        if (resultado != RESULT_OK) {
            Toast.makeText(this, "Foto cancelada.", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] opcoes = {"Cheio (100%)", "3/4 (75%)", "Metade (50%)",
            "1/4 (25%)", "Reserva (10%)"};
        int[] valores = {100, 75, 50, 25, 10};
        new android.app.AlertDialog.Builder(this)
            .setTitle("⛽ Confira o marcador")
            .setMessage("Não li o painel automaticamente. "
                + "Olhando a foto, como está o tanque?")
            .setItems(opcoes, (d, qual) -> {
                Plano.definirNivel(prefs, valores[qual]);
                nivel.setProgress(valores[qual]);
                atualizaNivel();
                atualizarResumo();
                Toast.makeText(this, "Tanque atualizado: " + valores[qual] + "%",
                    Toast.LENGTH_SHORT).show();
            })
            .setNegativeButton("Cancelar", null)
            .show();
    }

    void atualizarFavoritos() {
        if (casaTxt == null) return;
        casaTxt.setText(textoFavorito("Casa"));
        trabalhoTxt.setText(textoFavorito("Trabalho"));
    }

    String textoFavorito(String qual) {
        if (!Plano.temFavorito(prefs, qual)) {
            return "Ainda não definido — toque para buscar o endereço.";
        }
        String endereco = Plano.favoritoEndereco(prefs, qual);
        return Plano.favoritoNome(prefs, qual)
            + (endereco.isEmpty() ? "" : " · " + endereco)
            + " (toque para trocar)";
    }

    @Override protected void onPause() {
        super.onPause();
        salvarPrefs(); // sair da tela não perde o que foi digitado
    }

    void salvarPrefs() {
        // só carimba a data se o nível mudou de verdade nesta tela
        if (nivel.getProgress() != Plano.nivelTanque(prefs)) {
            Plano.definirNivel(prefs, nivel.getProgress());
        }
        prefs.edit()
            .putString("consumo", consumo.getText().toString())
            .putString("tanque", tanque.getText().toString())
            .putBoolean("naoRecalcular", naoRecalcular.isChecked())
            .putBoolean("evitarTerra", evitarTerra.isChecked())
            .putBoolean("evitarPedagio", evitarPedagio.isChecked())
            .putBoolean("evitarBalsa", evitarBalsa.isChecked())
            .putBoolean("preferirViaPrincipal", preferirViaPrincipal.isChecked())
            .putString("tomtomKey", tomtomKey.getText().toString().trim())
            .apply();
        atualizarResumo();
    }

    void atualizarResumo() {
        if (resumoTxt != null) resumoTxt.setText(Plano.resumo(this));
    }

    void atualizaNivel() {
        nivelTxt.setText("Nível do tanque ao sair: " + nivel.getProgress()
            + "% (" + Plano.idadeNivel(prefs) + ")");
    }

    TextView rotulo(String texto) { return Ui.txt(this, texto, 16, true, Ui.TEXTO); }

    EditText campo(String valor) {
        EditText e = new EditText(this);
        e.setText(valor);
        e.setTextSize(19);
        e.setTextColor(Ui.TEXTO);
        e.setBackground(Ui.cartao(this));
        e.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14));
        e.setMinHeight(Ui.dp(this, 60));
        return e;
    }

    LinearLayout colunaCampo(String rotulo, EditText campo) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setLayoutParams(new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        c.setPadding(0, 0, Ui.dp(this, 8), 0);
        c.addView(rotulo(rotulo));
        c.addView(campo);
        return c;
    }

    View espaco(int altura) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, Ui.dp(this, altura)));
        return v;
    }
}
