package br.ronis.paradacerta;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.io.File;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Mapa próprio com tiles TomTom via proxy (raster, Web Mercator), sem biblioteca externa,
 * para caber no build manual sem Gradle.
 *
 * v0.6 — viagem curta útil: instrução real do OSRM com nome de rua
 * ("Vire à direita na Rua X em 300 m"); sem manobras guardadas, volta
 * à instrução simplificada da linha.
 * v0.5 — paradas reais: marcador no lugar (posto/restaurante/cidade),
 * rótulo com cidade e km, e linha ligando o marcador ao ponto da rota
 * quando há desvio, para nunca parecer solto longe da estrada.
 * v0.4 — rota dinâmica: desenha a rota atual escolhida pelo usuário
 * (qualquer destino), não só Horizonte→Novo Oriente.
 * v0.3 — navegação visual próxima:
 * - Ao abrir com GPS e ao começar a viagem, zoom de rua (~16,5) centrado
 *   na posição, um pouco abaixo do meio da tela para ver a estrada à frente.
 * - Modo "seguir": o mapa acompanha o GPS sozinho conforme você anda.
 *   Arrastar o mapa pausa o acompanhamento; o botão de retomar aparece.
 * - Marcador com direção (seta no rumo do GPS), trecho já percorrido em
 *   cinza e trecho restante em laranja bem destacado.
 * - Informação de navegação calculada da polyline: distância restante,
 *   distância até fora da rota e próxima curva relevante (seta + distância).
 */
public class MapaView extends View {

    public interface Ouvinte {
        void acompanhamentoMudou(boolean seguindo, boolean visaoGeral);
    }

    /** Informação de navegação derivada da posição sobre a rota. */
    public static class Info {
        public boolean temGps = false;
        public double kmNaRota = 0;          // quanto da rota já foi percorrido
        public double kmRestantes = 0;
        public double metrosForaDaRota = 0;
        public String seta = "⬆";
        public String instrucao = "Siga pela rota";
    }


    private static final double ZOOM_RUA = 16.5;

    private double centroLat = -4.85, centroLon = -39.65;
    private double zoom = 8.0;
    private Double gpsLat = null, gpsLon = null;
    private Float gpsRumo = null;
    private float gpsPrecisaoM = 0;
    private boolean seguindo = true;      // começa pronto para seguir o GPS
    private boolean visaoGeral = false;
    private boolean primeiroFix = true;
    private Ouvinte ouvinte;
    private final Info info = new Info();

    // rota atual (dinâmica) e distâncias acumuladas ao longo dela
    private Plano.RotaAtual rota = Plano.rotaPadrao();
    private double[] kmAcumulado = Plano.kmAcumulado(rota.pontos);
    private double kmTotalRota = kmAcumulado.length > 0
        ? kmAcumulado[kmAcumulado.length - 1] : 0;

    // LRU limitado: cache sem teto estourava memória em viagem longa
    private final Map<String, Bitmap> memoria =
        new LinkedHashMap<String, Bitmap>(64, 0.75f, true) {
            @Override protected boolean removeEldestEntry(
                    Map.Entry<String, Bitmap> eldest) {
                return size() > 120;
            }
        };
    private double ultimoKm = -1; // progresso monotônico (v0.12)
    private final Set<String> baixando = new HashSet<>();
    private final ExecutorService rede = Executors.newFixedThreadPool(4);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ScaleGestureDetector pinca;
    private final GestureDetector gestos;
    private float ultimoX, ultimoY, inicioX, inicioY;
    private boolean arrastando = false;

    private final Paint pFundo = new Paint();
    private final Paint pRotaBorda = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pRota = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pRotaFeita = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pMarcador = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pMarcadorBorda = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pTexto = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pTextoFundo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pGps = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pGpsCirculo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pAtribuicao = new Paint(Paint.ANTI_ALIAS_FLAG);

    public MapaView(Context ctx) {
        super(ctx);
        setBackgroundColor(Color.parseColor("#E8E0D0"));
        pFundo.setColor(Color.parseColor("#E8E0D0"));
        pRotaBorda.setColor(Color.WHITE);
        pRotaBorda.setStyle(Paint.Style.STROKE);
        pRotaBorda.setStrokeCap(Paint.Cap.ROUND);
        pRotaBorda.setStrokeJoin(Paint.Join.ROUND);
        pRota.setColor(Color.parseColor("#EA580C"));
        pRota.setStyle(Paint.Style.STROKE);
        pRota.setStrokeCap(Paint.Cap.ROUND);
        pRota.setStrokeJoin(Paint.Join.ROUND);
        pRotaFeita.setColor(Color.parseColor("#78716C"));
        pRotaFeita.setStyle(Paint.Style.STROKE);
        pRotaFeita.setStrokeCap(Paint.Cap.ROUND);
        pRotaFeita.setStrokeJoin(Paint.Join.ROUND);
        pMarcadorBorda.setColor(Color.WHITE);
        pMarcadorBorda.setStyle(Paint.Style.FILL);
        pTexto.setColor(Color.parseColor("#1C1917"));
        pTexto.setTextSize(dp(13));
        pTexto.setFakeBoldText(true);
        pTextoFundo.setColor(Color.argb(200, 255, 255, 255));
        pGps.setColor(Color.parseColor("#2563EB"));
        pGpsCirculo.setColor(Color.argb(60, 37, 99, 235));
        pAtribuicao.setColor(Color.parseColor("#44403C"));
        pAtribuicao.setTextSize(dp(10));

        pinca = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                zoom = clampZoom(zoom + Math.log(d.getScaleFactor()) / Math.log(2));
                invalidate();
                return true;
            }
        });
        gestos = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDoubleTap(MotionEvent e) {
                zoom = clampZoom(zoom + 1);
                invalidate();
                return true;
            }
        });
    }

    private float dp(float v) { return v * getResources().getDisplayMetrics().density; }
    private double clampZoom(double z) { return Math.max(5, Math.min(18, z)); }

    public void setOuvinte(Ouvinte o) { ouvinte = o; }
    public Plano.RotaAtual rota() { return rota; }
    public Double gpsLat() { return gpsLat; }
    public Double gpsLon() { return gpsLon; }

    /** Troca a rota desenhada (nova escolha, limpar, inverter). */
    public void setRota(Plano.RotaAtual nova) {
        rota = nova;
        kmAcumulado = Plano.kmAcumulado(rota.pontos);
        kmTotalRota = kmAcumulado.length > 0 ? kmAcumulado[kmAcumulado.length - 1] : 0;
        projSegmento = 0;
        ultimoKm = -1;
        info.kmNaRota = 0;
        info.kmRestantes = rota.distanciaKm;
        info.metrosForaDaRota = 0;
        if (gpsLat != null && !rota.vazia()) calcularInfo(gpsLat, gpsLon);
        invalidate();
    }
    public boolean estaSeguindo() { return seguindo; }
    public boolean estaVisaoGeral() { return visaoGeral; }
    public Info info() { return info; }

    private void avisarOuvinte() {
        if (ouvinte != null) ouvinte.acompanhamentoMudou(seguindo, visaoGeral);
    }

    // ---- projeção Web Mercator ----
    // Seguindo, a posição fica a 66% da altura: sobra tela para a estrada à frente.
    private double fracY() { return seguindo ? 0.66 : 0.5; }
    private double mundoPx() { return 256.0 * Math.pow(2, zoom); }
    private double lonParaX(double lon) { return (lon + 180.0) / 360.0 * mundoPx(); }
    private double latParaY(double lat) {
        double s = Math.sin(Math.toRadians(Math.max(-85.05, Math.min(85.05, lat))));
        return (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * mundoPx();
    }
    private double xParaLon(double x) { return x / mundoPx() * 360.0 - 180.0; }
    private double yParaLat(double y) {
        double n = Math.PI - 2 * Math.PI * y / mundoPx();
        return Math.toDegrees(Math.atan(Math.sinh(n)));
    }
    private float telaX(double lon) {
        return (float) (getWidth() / 2.0 + (lonParaX(lon) - lonParaX(centroLon)));
    }
    private float telaY(double lat) {
        return (float) (getHeight() * fracY() + (latParaY(lat) - latParaY(centroLat)));
    }

    // ---- modos de câmera ----
    /** Enquadra a rota inteira na tela (qualquer rota, curta ou longa). */
    public void centralizarRota() {
        seguindo = false;
        visaoGeral = true;
        if (!rota.vazia() && getWidth() > 0) {
            double minLat = 90, maxLat = -90, minLon = 180, maxLon = -180;
            for (double[] pt : rota.pontos) {
                minLat = Math.min(minLat, pt[0]); maxLat = Math.max(maxLat, pt[0]);
                minLon = Math.min(minLon, pt[1]); maxLon = Math.max(maxLon, pt[1]);
            }
            centroLat = (minLat + maxLat) / 2;
            centroLon = (minLon + maxLon) / 2;
            double melhor = 5;
            for (double z = 18; z >= 5; z -= 0.25) {
                double mundo = 256.0 * Math.pow(2, z);
                double largPx = Math.abs(maxLon - minLon) / 360.0 * mundo;
                double s1 = Math.sin(Math.toRadians(maxLat));
                double s2 = Math.sin(Math.toRadians(minLat));
                double altPx = Math.abs(
                    (Math.log((1 + s1) / (1 - s1)) - Math.log((1 + s2) / (1 - s2)))
                        / (4 * Math.PI)) * mundo;
                if (largPx <= getWidth() * 0.86 && altPx <= getHeight() * 0.62) {
                    melhor = z;
                    break;
                }
            }
            zoom = clampZoom(Math.min(melhor, 16.5));
        }
        invalidate();
        avisarOuvinte();
    }

    /** Volta a seguir a posição, em zoom de rua. Retorna false sem GPS ainda. */
    public boolean seguirGps() {
        seguindo = true;
        visaoGeral = false;
        if (gpsLat == null) { avisarOuvinte(); return false; }
        centroLat = gpsLat; centroLon = gpsLon;
        zoom = ZOOM_RUA;
        invalidate();
        avisarOuvinte();
        return true;
    }

    public void definirGps(double lat, double lon, float precisaoM, Float rumoGraus) {
        gpsLat = lat; gpsLon = lon; gpsPrecisaoM = precisaoM;
        if (rumoGraus != null) gpsRumo = rumoGraus;
        if (seguindo) {
            centroLat = lat; centroLon = lon;
            if (primeiroFix) zoom = ZOOM_RUA; // abre já perto, na rua
        }
        primeiroFix = false;
        calcularInfo(lat, lon);
        invalidate();
    }

    public void zoomMais() { zoom = clampZoom(zoom + 1); invalidate(); }
    public void zoomMenos() { zoom = clampZoom(zoom - 1); invalidate(); }

    @Override public boolean onTouchEvent(MotionEvent e) {
        pinca.onTouchEvent(e);
        gestos.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                ultimoX = inicioX = e.getX();
                ultimoY = inicioY = e.getY();
                arrastando = true;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (arrastando && e.getPointerCount() == 1 && !pinca.isInProgress()) {
                    double dx = e.getX() - ultimoX, dy = e.getY() - ultimoY;
                    centroLon = xParaLon(lonParaX(centroLon) - dx);
                    centroLat = yParaLat(latParaY(centroLat) - dy);
                    ultimoX = e.getX(); ultimoY = e.getY();
                    // arrastar de verdade pausa o acompanhamento (toque curto não)
                    if (seguindo && Math.hypot(e.getX() - inicioX, e.getY() - inicioY) > dp(14)) {
                        seguindo = false;
                        visaoGeral = false;
                        avisarOuvinte();
                    }
                    invalidate();
                } else {
                    ultimoX = e.getX(); ultimoY = e.getY();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                arrastando = false;
                performClick();
                return true;
        }
        return true;
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    // ---- navegação sobre a polyline ----
    private static double rumoGraus(double lat1, double lon1, double lat2, double lon2) {
        double dLon = Math.toRadians(lon2 - lon1);
        double y = Math.sin(dLon) * Math.cos(Math.toRadians(lat2));
        double x = Math.cos(Math.toRadians(lat1)) * Math.sin(Math.toRadians(lat2))
            - Math.sin(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.cos(dLon);
        return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
    }

    // ponto projetado na rota (para desenhar feito/restante)
    private double projLat, projLon;
    private int projSegmento = 0;

    private void calcularInfo(double lat, double lon) {
        info.temGps = true;
        if (rota.vazia()) {
            info.kmNaRota = 0;
            info.kmRestantes = 0;
            info.metrosForaDaRota = 0;
            info.seta = "⬆";
            info.instrucao = "Escolha um destino";
            return;
        }
        // projeção no segmento mais próximo, em metros locais
        double cosLat = Math.cos(Math.toRadians(lat));
        double px = lon * 111320 * cosLat, py = lat * 110540;
        double melhorDist2 = Double.MAX_VALUE;
        double melhorKm = 0;
        for (int i = 0; i < rota.pontos.length - 1; i++) {
            double ax = rota.pontos[i][1] * 111320 * cosLat;
            double ay = rota.pontos[i][0] * 110540;
            double bx = rota.pontos[i + 1][1] * 111320 * cosLat;
            double by = rota.pontos[i + 1][0] * 110540;
            double dx = bx - ax, dy = by - ay;
            double comp2 = dx * dx + dy * dy;
            double t = comp2 == 0 ? 0 : ((px - ax) * dx + (py - ay) * dy) / comp2;
            t = Math.max(0, Math.min(1, t));
            double qx = ax + t * dx, qy = ay + t * dy;
            double dist2 = (px - qx) * (px - qx) + (py - qy) * (py - qy);
            if (dist2 < melhorDist2) {
                melhorDist2 = dist2;
                projSegmento = i;
                projLat = rota.pontos[i][0] + t * (rota.pontos[i + 1][0] - rota.pontos[i][0]);
                projLon = rota.pontos[i][1] + t * (rota.pontos[i + 1][1] - rota.pontos[i][1]);
                melhorKm = kmAcumulado[i] + t * (kmAcumulado[i + 1] - kmAcumulado[i]);
            }
        }
        // Progresso monotônico com histerese: snap global pulava em
        // ida/volta e rua paralela. Se o salto é implausível (volta
        // >300 m ou avança >2 km) e há projeção razoável perto do
        // progresso anterior, fica com ela. Salto grande só com
        // evidência forte (muito mais perto da linha).
        if (ultimoKm >= 0 && (melhorKm < ultimoKm - 0.3
                || melhorKm > ultimoKm + 2.0)) {
            double[] janela = projetarJanela(lat, lon,
                Math.max(0, ultimoKm - 0.3), ultimoKm + 2.0);
            if (janela != null && Math.sqrt(melhorDist2) > 30
                    && janela[1] < Math.sqrt(melhorDist2) + 80) {
                melhorKm = janela[0];
                melhorDist2 = janela[1] * janela[1];
                projSegmento = (int) janela[2];
                projLat = janela[3]; projLon = janela[4];
            }
        }
        ultimoKm = melhorKm;
        info.kmNaRota = melhorKm;
        info.kmRestantes = Math.max(0, kmTotalRota - melhorKm);
        info.metrosForaDaRota = Math.sqrt(melhorDist2);

        // instrução REAL do OSRM (nome de rua), quando a rota as tem
        if (!rota.manobras.isEmpty()) {
            Plano.Manobra proxima = null;
            for (Plano.Manobra m : rota.manobras) {
                if (m.km > melhorKm + 0.03) { proxima = m; break; }
            }
            if (proxima == null) {
                info.seta = "🏁";
                info.instrucao = "Você chegou: " + rota.destinoNome;
            } else {
                info.seta = proxima.seta;
                double faltaKm = proxima.km - melhorKm;
                info.instrucao = proxima.chegada || faltaKm < 0.05
                    ? proxima.texto
                    : proxima.texto + " em " + Plano.formatarDistancia(faltaKm);
            }
            return;
        }

        // reserva: próxima curva relevante na linha (mudança de rumo >= 35°).
        // Simplificado de propósito (a polyline é resumida): serve para
        // antecipar "onde entrar", não substitui instrução curva a curva.
        info.seta = "⬆";
        info.instrucao = "Siga pela rota";
        for (int i = Math.max(1, projSegmento + 1); i < rota.pontos.length - 1; i++) {
            double distKm = kmAcumulado[i] - melhorKm;
            if (distKm < 0.04) continue;
            if (distKm > 8) break;
            int antes = i - 1;
            while (antes > 0 && kmAcumulado[i] - kmAcumulado[antes] < 0.08) antes--;
            int depois = i + 1;
            while (depois < rota.pontos.length - 1
                    && kmAcumulado[depois] - kmAcumulado[i] < 0.08) depois++;
            double rumoAntes = rumoGraus(rota.pontos[antes][0], rota.pontos[antes][1],
                rota.pontos[i][0], rota.pontos[i][1]);
            double rumoDepois = rumoGraus(rota.pontos[i][0], rota.pontos[i][1],
                rota.pontos[depois][0], rota.pontos[depois][1]);
            double diff = ((rumoDepois - rumoAntes + 540) % 360) - 180;
            if (Math.abs(diff) >= 35) {
                boolean direita = diff > 0;
                info.seta = Math.abs(diff) > 100 ? (direita ? "➡" : "⬅") : (direita ? "↱" : "↰");
                info.instrucao = "Vire à " + (direita ? "direita" : "esquerda")
                    + " em " + Plano.formatarDistancia(distKm);
                break;
            }
        }
    }

    /** Projeção restrita a uma janela de km da rota. {km, distM, seg, lat, lon} */
    private double[] projetarJanela(double lat, double lon,
                                    double kmMin, double kmMax) {
        double cosLat = Math.cos(Math.toRadians(lat));
        double px = lon * 111320 * cosLat, py = lat * 110540;
        double melhorDist2 = Double.MAX_VALUE, melhorKm = 0;
        int melhorSeg = -1;
        double mLat = lat, mLon = lon;
        for (int i = 0; i < rota.pontos.length - 1; i++) {
            if (kmAcumulado[i + 1] < kmMin || kmAcumulado[i] > kmMax) continue;
            double ax = rota.pontos[i][1] * 111320 * cosLat;
            double ay = rota.pontos[i][0] * 110540;
            double bx = rota.pontos[i + 1][1] * 111320 * cosLat;
            double by = rota.pontos[i + 1][0] * 110540;
            double dx = bx - ax, dy = by - ay;
            double comp2 = dx * dx + dy * dy;
            double t = comp2 == 0 ? 0 : ((px - ax) * dx + (py - ay) * dy) / comp2;
            t = Math.max(0, Math.min(1, t));
            double qx = ax + t * dx, qy = ay + t * dy;
            double dist2 = (px - qx) * (px - qx) + (py - qy) * (py - qy);
            if (dist2 < melhorDist2) {
                melhorDist2 = dist2;
                melhorSeg = i;
                mLat = rota.pontos[i][0] + t * (rota.pontos[i + 1][0] - rota.pontos[i][0]);
                mLon = rota.pontos[i][1] + t * (rota.pontos[i + 1][1] - rota.pontos[i][1]);
                melhorKm = kmAcumulado[i] + t * (kmAcumulado[i + 1] - kmAcumulado[i]);
            }
        }
        if (melhorSeg < 0) return null;
        return new double[]{melhorKm, Math.sqrt(melhorDist2), melhorSeg, mLat, mLon};
    }

    @Override protected void onDetachedFromWindow() {
        rede.shutdownNow();
        super.onDetachedFromWindow();
    }

    // ---- desenho ----
    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        c.drawRect(0, 0, w, h, pFundo);

        int zTile = (int) Math.round(zoom);
        double escala = Math.pow(2, zoom - zTile);
        double tilePx = 256 * escala;
        double mundoTile = 256.0 * Math.pow(2, zTile);
        double cx = (centroLon + 180) / 360.0 * mundoTile;
        double s = Math.sin(Math.toRadians(centroLat));
        double cy = (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * mundoTile;
        double origemX = cx - (w / 2.0) / escala;
        double origemY = cy - (h * fracY()) / escala;
        int tx0 = (int) Math.floor(origemX / 256), tx1 = (int) Math.floor((origemX + w / escala) / 256);
        int ty0 = (int) Math.floor(origemY / 256), ty1 = (int) Math.floor((origemY + h / escala) / 256);
        int maxTile = (int) Math.pow(2, zTile);
        for (int tx = tx0; tx <= tx1; tx++) {
            for (int ty = ty0; ty <= ty1; ty++) {
                if (ty < 0 || ty >= maxTile) continue;
                int txWrap = ((tx % maxTile) + maxTile) % maxTile;
                float left = (float) ((tx * 256 - origemX) * escala);
                float top = (float) ((ty * 256 - origemY) * escala);
                Bitmap bmp = tile(zTile, txWrap, ty);
                if (bmp != null) {
                    c.drawBitmap(bmp, null,
                        new RectF(left, top, left + (float) tilePx + 1, top + (float) tilePx + 1), null);
                } else {
                    pTextoFundo.setColor(Color.parseColor("#DDD6C4"));
                    c.drawRect(left, top, left + (float) tilePx, top + (float) tilePx, pTextoFundo);
                    pTextoFundo.setColor(Color.argb(200, 255, 255, 255));
                }
            }
        }

        // rota: feito em cinza, restante em laranja destacado
        boolean perto = zoom >= 13;
        if (!rota.vazia()) {
        Path restante = new Path();
        Path feita = new Path();
        if (info.temGps) {
            feita.moveTo(telaX(rota.pontos[0][1]), telaY(rota.pontos[0][0]));
            for (int i = 1; i <= projSegmento; i++)
                feita.lineTo(telaX(rota.pontos[i][1]), telaY(rota.pontos[i][0]));
            feita.lineTo(telaX(projLon), telaY(projLat));
            restante.moveTo(telaX(projLon), telaY(projLat));
            for (int i = projSegmento + 1; i < rota.pontos.length; i++)
                restante.lineTo(telaX(rota.pontos[i][1]), telaY(rota.pontos[i][0]));
        } else {
            for (int i = 0; i < rota.pontos.length; i++) {
                float x = telaX(rota.pontos[i][1]);
                float y = telaY(rota.pontos[i][0]);
                if (i == 0) restante.moveTo(x, y); else restante.lineTo(x, y);
            }
        }
        pRotaFeita.setStrokeWidth(dp(perto ? 6 : 4));
        c.drawPath(feita, pRotaFeita);
        pRotaBorda.setStrokeWidth(dp(perto ? 12 : 9));
        c.drawPath(restante, pRotaBorda);
        pRota.setStrokeWidth(dp(perto ? 7.5f : 5));
        c.drawPath(restante, pRota);
        }

        // marcadores: saída, paradas REAIS e destino. Parada genérica/
        // estimada de versão antiga nunca ganha marcador (v0.7).
        for (Plano.Ponto ponto : rota.paradas) {
            if (ponto.paradaSugerida && !ponto.exibivel()) continue;
            float x = telaX(ponto.lon);
            float y = telaY(ponto.lat);
            if (x < -dp(60) || x > w + dp(60) || y < -dp(60) || y > h + dp(60)) continue;
            boolean ponta = ponto.km == 0 || ponto.km >= rota.distanciaKm - 0.5;
            // linha do desvio: do lugar real até o ponto dele na rota
            if (ponto.paradaSugerida && ponto.desvioKm > 0.05) {
                Paint pDesvio = new Paint(Paint.ANTI_ALIAS_FLAG);
                pDesvio.setColor(Color.parseColor("#EA580C"));
                pDesvio.setStyle(Paint.Style.STROKE);
                pDesvio.setStrokeWidth(dp(2.5f));
                pDesvio.setPathEffect(new android.graphics.DashPathEffect(
                    new float[]{dp(6), dp(5)}, 0));
                c.drawLine(x, y, telaX(ponto.projLon), telaY(ponto.projLat), pDesvio);
            }
            float r = dp(ponta ? 9 : 7);
            c.drawCircle(x, y, r + dp(2), pMarcadorBorda);
            pMarcador.setColor(ponta ? Color.parseColor("#166534")
                : ponto.paradaSugerida ? Color.parseColor("#EA580C")
                : Color.parseColor("#57534E"));
            c.drawCircle(x, y, r, pMarcador);
            if (zoom < 14.5) {
                String nomeCurto = ponto.nome
                    .replace(" (saída)", "").replace(" (chegada)", "");
                String rotulo = ponto.paradaSugerida
                    ? "🛑 " + nomeCurto + " · km " + Math.round(ponto.km)
                    : nomeCurto;
                float tw = pTexto.measureText(rotulo);
                float lx = x + dp(11), ly = y - dp(8);
                if (lx + tw > w) lx = x - dp(11) - tw;
                c.drawRoundRect(new RectF(lx - dp(4), ly - dp(13), lx + tw + dp(4), ly + dp(4)), dp(4), dp(4), pTextoFundo);
                c.drawText(rotulo, lx, ly, pTexto);
            }
        }

        // posição GPS: seta no rumo quando andando, bolinha quando parado
        if (gpsLat != null) {
            float x = telaX(gpsLon), y = telaY(gpsLat);
            if (gpsPrecisaoM > 0) {
                double metrosPorPx = 156543.03 * Math.cos(Math.toRadians(gpsLat)) / Math.pow(2, zoom);
                float raio = (float) (gpsPrecisaoM / metrosPorPx);
                if (raio > dp(14) && raio < dp(160)) c.drawCircle(x, y, raio, pGpsCirculo);
            }
            if (gpsRumo != null) {
                c.save();
                c.translate(x, y);
                c.rotate(gpsRumo);
                Path seta = new Path();
                seta.moveTo(0, -dp(20));
                seta.lineTo(dp(13), dp(15));
                seta.lineTo(0, dp(8));
                seta.lineTo(-dp(13), dp(15));
                seta.close();
                Paint borda = new Paint(Paint.ANTI_ALIAS_FLAG);
                borda.setColor(Color.WHITE);
                borda.setStyle(Paint.Style.STROKE);
                borda.setStrokeWidth(dp(4));
                borda.setStrokeJoin(Paint.Join.ROUND);
                c.drawPath(seta, borda);
                c.drawPath(seta, pGps);
                c.restore();
            } else {
                c.drawCircle(x, y, dp(12), pMarcadorBorda);
                c.drawCircle(x, y, dp(8.5f), pGps);
            }
        }

        // atribuição do mapa TomTom (acima da barra de abas)
        String atr = "© TomTom";
        float aw = pAtribuicao.measureText(atr);
        Paint fundoAtr = new Paint();
        fundoAtr.setColor(Color.argb(170, 255, 255, 255));
        float base = h - dp(218);
        c.drawRect(w - aw - dp(10), base - dp(14), w, base + dp(4), fundoAtr);
        c.drawText(atr, w - aw - dp(5), base, pAtribuicao);
    }

    // ---- tiles: memória -> disco -> rede ----
    private Bitmap tile(int z, int x, int y) {
        String chave = z + "/" + x + "/" + y;
        Bitmap bmp = memoria.get(chave);
        if (bmp != null) return bmp;
        // disco/rede fora do onDraw: placeholder até carregar (v0.12)
        if (!baixando.contains(chave)) {
            baixando.add(chave);
            rede.execute(() -> {
                Bitmap carregado = null;
                File f = MapaOffline.arquivoTile(getContext(), z, x, y);
                if (MapaOffline.tileValido(f)) {
                    carregado = BitmapFactory.decodeFile(f.getAbsolutePath());
                }
                if (carregado == null
                        && MapaOffline.baixarTile(getContext(), z, x, y)) {
                    carregado = BitmapFactory.decodeFile(f.getAbsolutePath());
                }
                if (carregado == null && f.exists() && f.length() >= 100) {
                    // sem internet: cache vencido ainda é melhor que nada
                    carregado = BitmapFactory.decodeFile(f.getAbsolutePath());
                }
                final Bitmap pronto = carregado;
                ui.post(() -> {
                    baixando.remove(chave);
                    if (pronto != null) {
                        memoria.put(chave, pronto);
                        invalidate();
                    }
                });
            });
        }
        return null;
    }
}
