package br.ronis.paradacerta;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Tela do PLANO: resumo da viagem e, em viagem longa, paradas REAIS a
 * cada ~2h (cidade, lugar, km, tempo dirigindo e desvio — v0.5).
 * v0.7: parada genérica/estimada de versão antiga nunca aparece aqui;
 * rota longa guardada sem lugar real recalcula as paradas ao abrir e,
 * sem internet, mostra aviso honesto com botão para recalcular.
 * Em viagem curta (v0.6) não há parada sugerida: só saída, chegada,
 * tempo e chegada estimada, como navegação do dia a dia.
 * download offline e checagem online (que pergunta antes de desviar).
 * Separada da tela do mapa de propósito — nada de página única.
 */
public class ParadasActivity extends Activity {

    SharedPreferences prefs;
    TextView resumoTxt, progressoTxt, tituloParadasTxt;
    LinearLayout paradasBox;
    Button btnRecalcularParadas;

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

        coluna.addView(Ui.cabecalho(this, "🧭 Plano", ""));
        coluna.addView(espaco(14));

        resumoTxt = Ui.txt(this, "", 17, false, Ui.TEXTO);
        resumoTxt.setBackground(Ui.cartao(this));
        resumoTxt.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));
        coluna.addView(resumoTxt);
        coluna.addView(espaco(16));

        tituloParadasTxt = Ui.txt(this, "Paradas", 20, true, Ui.TEXTO);
        coluna.addView(tituloParadasTxt);
        btnRecalcularParadas = Ui.botao(this, "🛑 Recalcular paradas reais agora",
            Ui.LARANJA, Color.WHITE, 17);
        btnRecalcularParadas.setLayoutParams(larguraTotal());
        btnRecalcularParadas.setVisibility(View.GONE);
        btnRecalcularParadas.setOnClickListener(v -> {
            btnRecalcularParadas.setEnabled(false);
            btnRecalcularParadas.setText("🛑 Buscando paradas reais…");
            Plano.recalcularParadasSePreciso(this, this::atualizar);
            // se a tentativa foi barrada pelo intervalo mínimo, reabilita
            btnRecalcularParadas.postDelayed(this::atualizar, 1500);
        });
        coluna.addView(btnRecalcularParadas);
        paradasBox = new LinearLayout(this);
        paradasBox.setOrientation(LinearLayout.VERTICAL);
        coluna.addView(paradasBox);
        coluna.addView(espaco(16));

        Button baixar = Ui.botao(this, "⬇️ Baixar rota e mapa para usar offline",
            Ui.VERDE, Color.WHITE, 18);
        baixar.setLayoutParams(larguraTotal());
        baixar.setOnClickListener(v -> baixarOffline());
        coluna.addView(baixar);
        coluna.addView(espaco(10));

        Button checar = Ui.botao(this, "🌐 Checar problemas na rota (online)",
            Ui.ESCURO, Color.WHITE, 18);
        checar.setLayoutParams(larguraTotal());
        checar.setOnClickListener(v -> checarOnline());
        coluna.addView(checar);

        progressoTxt = Ui.txt(this, "", 16, true, Ui.TEXTO);
        progressoTxt.setPadding(0, Ui.dp(this, 12), 0, 0);
        coluna.addView(progressoTxt);

        root.addView(scroll);

        LinearLayout abas = Ui.barraAbas(this, 1);
        FrameLayout.LayoutParams lpAbas = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lpAbas.gravity = Gravity.BOTTOM;
        abas.setLayoutParams(lpAbas);
        root.addView(abas);

        setContentView(root);
        atualizar();
    }

    @Override protected void onResume() {
        super.onResume();
        atualizar();
        // rota antiga sem lugar real: recalcula as paradas sozinho
        Plano.recalcularParadasSePreciso(this, this::atualizar);
    }

    void atualizar() {
        resumoTxt.setText(Plano.resumo(this));
        Plano.RotaAtual rota = Plano.rotaAtual(this);
        boolean precisa = rota.precisaRecalcularParadas();
        tituloParadasTxt.setText("🛑 Paradas");
        tituloParadasTxt.setVisibility(
            rota.longa() ? View.VISIBLE : View.GONE);
        btnRecalcularParadas.setVisibility(precisa ? View.VISIBLE : View.GONE);
        btnRecalcularParadas.setEnabled(true);
        btnRecalcularParadas.setText(Plano.recalculandoParadas()
            ? "🛑 Buscando paradas reais…"
            : "🛑 Recalcular paradas reais agora");
        paradasBox.removeAllViews();
        if (precisa) {
            // nada de parada genérica/estimada na tela: aviso honesto
            paradasBox.addView(cartaoAviso(Plano.recalculandoParadas()
                ? "🔎 Buscando paradas reais perto da rota…"
                : "⚠️ Paradas sem lugar confirmado. "
                    + "Recalcule com internet."));
        }
        for (Plano.Ponto p : rota.paradas) {
            if (p.paradaSugerida && !p.exibivel()) {
                // buscada e sem lugar mapeado: referência honesta da
                // cidade do trecho, sem fingir que é uma parada
                if (!p.generica() && p.buscada) {
                    paradasBox.addView(cartaoSemLugar(rota, p));
                }
                continue; // genérica/estimada: nunca exibir
            }
            paradasBox.addView(cartaoPonto(rota, p));
        }
    }

    LinearLayout cartaoBase() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.cartao(this));
        card.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        card.setLayoutParams(lp);
        return card;
    }

    LinearLayout cartaoAviso(String texto) {
        LinearLayout card = cartaoBase();
        card.addView(Ui.txt(this, texto, 15, false, Ui.TEXTO));
        return card;
    }

    /** Pausa buscada sem posto/restaurante mapeado: cidade, sem fingir parada. */
    LinearLayout cartaoSemLugar(Plano.RotaAtual rota, Plano.Ponto p) {
        LinearLayout card = cartaoBase();
        card.addView(Ui.txt(this,
            "⏸ Pausa por volta do km " + Math.round(p.km) + " · " + p.nome,
            17, true, Ui.TEXTO));
        card.addView(Ui.txt(this,
            "após ~" + Plano.formatarDuracao(p.km / rota.velMedia())
                + " dirigindo\n" + p.servicos,
            15, false, Ui.TEXTO));
        return card;
    }

    LinearLayout cartaoPonto(Plano.RotaAtual rota, Plano.Ponto p) {
        LinearLayout card = cartaoBase();
        boolean saida = p.km == 0;
        String titulo = p.paradaSugerida
            ? "🛑 " + p.nome + " · km " + Math.round(p.km)
            : saida ? "• " + p.nome
            : "• " + p.nome + " · km " + Math.round(p.km);
        card.addView(Ui.txt(this, titulo, 18, true,
            p.paradaSugerida ? Ui.LARANJA : Ui.TEXTO));
        StringBuilder detalhe = new StringBuilder();
        if (p.paradaSugerida) {
            detalhe.append("após ~")
                .append(Plano.formatarDuracao(p.km / rota.velMedia()))
                .append(" dirigindo");
            if (!p.local.isEmpty()) detalhe.append("\n📍 ").append(p.local);
            detalhe.append("\n").append(p.servicos);
            detalhe.append(" · ").append(p.desvioKm < 0.05
                ? "na beira da rota"
                : "desvio de " + Plano.formatarDistancia(p.desvioKm) + " da rota");
            detalhe.append("\n⏸ Pausa de 15 min: água e esticar as pernas.");
        } else if (saida) {
            detalhe.append(p.servicos);
        } else {
            detalhe.append("após ~")
                .append(Plano.formatarDuracao(p.km / rota.velMedia()))
                .append(" dirigindo · ").append(p.servicos);
        }
        card.addView(Ui.txt(this, detalhe.toString(), 15, false, Ui.TEXTO));
        return card;
    }

    void baixarOffline() {
        try {
            StringBuilder json = new StringBuilder();
            Plano.RotaAtual rota = Plano.rotaAtual(this);
            if (rota.vazia()) {
                Toast.makeText(this, "Escolha um destino no Mapa primeiro.",
                    Toast.LENGTH_LONG).show();
                return;
            }
            json.append("{\"origem\":\"").append(rota.origemNome)
                .append("\",\"destino\":\"").append(rota.destinoNome)
                .append("\",\"distanciaKm\":").append(Math.round(rota.distanciaKm))
                .append(",\"baixadoEm\":\"")
                .append(new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date()))
                .append("\",\"pontos\":[");
            for (int i = 0; i < rota.paradas.size(); i++) {
                if (i > 0) json.append(",");
                json.append("{\"nome\":\"").append(rota.paradas.get(i).nome)
                    .append("\",\"km\":").append(Math.round(rota.paradas.get(i).km)).append("}");
            }
            json.append("]}");
            File f = new File(getFilesDir(), "rota-offline.json");
            try (FileWriter w = new FileWriter(f)) { w.write(json.toString()); }
            prefs.edit().putBoolean("offline", true).apply();
            progressoTxt.setText("⬇️ Baixando o mapa da rota para offline…");
            MapaOffline.baixarMapaDaRota(this, rota.pontos, new MapaOffline.Progresso() {
                public void progresso(int feitos, int total) {
                    progressoTxt.setText("⬇️ Baixando mapa offline: " + feitos
                        + " de " + total + " pedaços do mapa…");
                }
                public void terminou(int baixados, int total) {
                    progressoTxt.setText("");
                    Toast.makeText(ParadasActivity.this,
                        "Mapa offline pronto: " + baixados + "/" + total,
                        Toast.LENGTH_SHORT).show();
                }
            });
        } catch (Exception e) {
            Toast.makeText(this, "Não consegui salvar: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    void checarOnline() {
        Toast.makeText(this,
            "Checagem simulada: nenhum desvio sugerido. "
                + "Obedeça à sinalização da rua.",
            Toast.LENGTH_LONG).show();
    }

    LinearLayout.LayoutParams larguraTotal() {
        return new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    View espaco(int altura) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, Ui.dp(this, altura)));
        return v;
    }
}
