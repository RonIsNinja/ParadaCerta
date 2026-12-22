package br.ronis.paradacerta;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Identidade visual compartilhada (v0.9): navegação limpa e profissional
 * — cartões brancos com sombra leve, hierarquia clara, botões grandes e
 * consistentes, barra de abas fixa. Tela só com o que a pessoa precisa
 * decidir ou saber dirigindo; explicação vai para o README.
 */
final class Ui {

    static final int LARANJA = Color.parseColor("#C2410C");
    static final int LARANJA_VIVO = Color.parseColor("#EA580C");
    static final int FUNDO = Color.parseColor("#F8FAFC");
    static final int TEXTO = Color.parseColor("#0F172A");
    static final int MUTED = Color.parseColor("#64748B");
    static final int VERDE = Color.parseColor("#15803D");
    static final int ESCURO = Color.parseColor("#0F172A");
    static final int CINZA_FUNDO = Color.parseColor("#E2E8F0");
    static final int PERIGO = Color.parseColor("#B91C1C");
    static final int AVISO_FUNDO = Color.parseColor("#FFF7ED");

    private Ui() {}

    static int dp(Context ctx, float v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable fundoArredondado(int cor, float raioDp, Context ctx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(cor);
        d.setCornerRadius(dp(ctx, raioDp));
        return d;
    }

    static GradientDrawable cartao(Context ctx) {
        GradientDrawable d = fundoArredondado(Color.WHITE, 20, ctx);
        d.setStroke(dp(ctx, 1), Color.parseColor("#E2E8F0"));
        return d;
    }

    static GradientDrawable cartaoAviso(Context ctx) {
        GradientDrawable d = fundoArredondado(AVISO_FUNDO, 16, ctx);
        d.setStroke(dp(ctx, 1), Color.parseColor("#FDBA74"));
        return d;
    }

    static TextView txt(Context ctx, String texto, float sp, boolean negrito, int cor) {
        TextView tv = new TextView(ctx);
        tv.setText(texto);
        tv.setTextSize(sp);
        tv.setTextColor(cor);
        if (negrito) tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setLineSpacing(0, 1.15f);
        return tv;
    }

    static Button botao(Context ctx, String texto, int fundo, int corTexto, float sp) {
        Button btn = new Button(ctx);
        btn.setText(texto);
        btn.setTextSize(sp);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setTextColor(corTexto);
        btn.setBackground(fundoArredondado(fundo, 16, ctx));
        btn.setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 14));
        btn.setMinHeight(dp(ctx, 56));
        btn.setAllCaps(false);
        btn.setElevation(dp(ctx, 2));
        return btn;
    }

    static Button botaoFlutuante(Context ctx, String simbolo) {
        Button btn = new Button(ctx);
        btn.setText(simbolo);
        btn.setTextSize(22);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setTextColor(TEXTO);
        btn.setBackground(fundoArredondado(Color.WHITE, 28, ctx));
        btn.setPadding(0, 0, 0, 0);
        btn.setAllCaps(false);
        btn.setElevation(dp(ctx, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(ctx, 54), dp(ctx, 54));
        lp.setMargins(0, dp(ctx, 5), 0, dp(ctx, 5));
        btn.setLayoutParams(lp);
        return btn;
    }

    /**
     * Barra de abas fixa no rodapé: Mapa, Plano e Carro são telas
     * separadas, nada de página única. atual: 0, 1 ou 2.
     */
    static LinearLayout barraAbas(Activity activity, int atual) {
        LinearLayout barra = new LinearLayout(activity);
        barra.setOrientation(LinearLayout.HORIZONTAL);
        barra.setBackgroundColor(Color.WHITE);
        barra.setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 10));
        barra.setElevation(dp(activity, 12));

        String[] rotulos = {"🗺️  Mapa", "🧭  Plano", "⚙️  Ajustes"};
        Class<?>[] telas = {MainActivity.class, ParadasActivity.class, CarroActivity.class};
        for (int i = 0; i < rotulos.length; i++) {
            final int indice = i;
            boolean selecionada = i == atual;
            Button aba = botao(activity, rotulos[i],
                selecionada ? ESCURO : Color.WHITE,
                selecionada ? Color.WHITE : MUTED, 16);
            aba.setGravity(Gravity.CENTER);
            aba.setMinHeight(dp(activity, 54));
            aba.setElevation(0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(activity, 4), 0, dp(activity, 4), 0);
            aba.setLayoutParams(lp);
            aba.setOnClickListener(v -> {
                if (indice == atual) return;
                Intent intent = new Intent(activity, telas[indice]);
                intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                activity.startActivity(intent);
            });
            barra.addView(aba);
        }
        return barra;
    }

    static LinearLayout cabecalho(Activity activity, String titulo, String subtitulo) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(txt(activity, titulo, 28, true, TEXTO));
        if (subtitulo != null && !subtitulo.isEmpty()) {
            box.addView(txt(activity, subtitulo, 15, false, MUTED));
        }
        return box;
    }
}
