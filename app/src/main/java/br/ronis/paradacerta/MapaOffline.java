package br.ronis.paradacerta;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Tiles TomTom via proxy (v0.13): cache em disco com validade e teto.
 * Decisão de offline honesta: isto é CACHE DE USO (o que você já viu,
 * válido por 30 dias), não um pacote de mapa offline para guardar para
 * sempre nem para redistribuir. Sem internet, o app mostra o cache que
 * tiver + a rota guardada; área nunca vista fica sem mapa até ter sinal.
 * Tiles OSM de versões antigas ficam em outra pasta e não são usados. */
final class MapaOffline {

    interface Progresso {
        void progresso(int feitos, int total);
        void terminou(int baixados, int total);
    }

    private MapaOffline() {}

    /** Validade do cache de tiles no aparelho. */
    static final long VALIDADE_MS = 30L * 24 * 60 * 60 * 1000;
    /** Teto aproximado do cache (arquivos), para não crescer sem limite. */
    static final int TETO_ARQUIVOS = 4000;

    static File arquivoTile(Context ctx, int z, int x, int y) {
        return new File(ctx.getFilesDir(),
            String.format(Locale.US, "tiles-tomtom/%d/%d/%d.png", z, x, y));
    }

    static boolean tileValido(File f) {
        return f.exists() && f.length() >= 100
            && System.currentTimeMillis() - f.lastModified() < VALIDADE_MS;
    }

    static boolean baixarTile(Context ctx, int z, int x, int y) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(String.format(Locale.US,
                "%s/api/tile/%d/%d/%d.png", Rede.PROXY_BASE, z, x, y));
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", "ParadaCerta/0.13 (Android; app pessoal de viagem longa)");
            if (conn.getResponseCode() != 200) return false;
            File f = arquivoTile(ctx, z, x, y);
            f.getParentFile().mkdirs();
            // temporário + rename: tile parcial não conta como baixado
            File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            if (tmp.length() < 100) { tmp.delete(); return false; }
            if (!tmp.renameTo(f)) { tmp.delete(); return f.length() >= 100; }
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static double extensaoKm(double[][] pontos) {
        double minLat = 90, maxLat = -90, minLon = 180, maxLon = -180;
        for (double[] p : pontos) {
            minLat = Math.min(minLat, p[0]); maxLat = Math.max(maxLat, p[0]);
            minLon = Math.min(minLon, p[1]); maxLon = Math.max(maxLon, p[1]);
        }
        return Plano.haversineKm(minLat, minLon, maxLat, maxLon);
    }

    /**
     * Pré-carrega no cache os tiles ao longo da rota nos zooms de visão
     * geral (8 a 11, até 13 em rota curta), pelo proxy TomTom.
     * Zoom de rua carrega online e entra no cache conforme você passa.
     * Não é download em massa do mapa: é o corredor da sua rota, com a
     * mesma validade de 30 dias do resto do cache.
     */
    private static final java.util.concurrent.atomic.AtomicBoolean BAIXANDO_OFFLINE =
        new java.util.concurrent.atomic.AtomicBoolean(false);

    static void baixarMapaDaRota(Context ctx, double[][] pontos, Progresso cb) {
        if (!BAIXANDO_OFFLINE.compareAndSet(false, true)) return; // já baixando
        ExecutorService rede = Executors.newFixedThreadPool(4);
        Handler ui = new Handler(Looper.getMainLooper());
        rede.execute(() -> {
            Set<String> alvos = new HashSet<>();
            int zMax = pontos.length > 0 && extensaoKm(pontos) < 120 ? 13 : 11;
            for (int z = 8; z <= zMax; z++) {
                int maxTile = (int) Math.pow(2, z);
                for (double[] p : pontos) {
                    double mundo = 256.0 * Math.pow(2, z);
                    int tx = (int) Math.floor((p[1] + 180) / 360.0 * mundo / 256);
                    double s = Math.sin(Math.toRadians(p[0]));
                    int ty = (int) Math.floor(
                        (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * mundo / 256);
                    for (int dx = -1; dx <= 1; dx++)
                        for (int dy = -1; dy <= 1; dy++) {
                            int xx = tx + dx, yy = ty + dy;
                            if (xx >= 0 && xx < maxTile && yy >= 0 && yy < maxTile)
                                alvos.add(z + "/" + xx + "/" + yy);
                        }
                }
            }
            int total = alvos.size(), feitos = 0, baixados = 0;
            for (String chave : alvos) {
                String[] partes = chave.split("/");
                int z = Integer.parseInt(partes[0]);
                int x = Integer.parseInt(partes[1]);
                int y = Integer.parseInt(partes[2]);
                File existente = arquivoTile(ctx, z, x, y);
                if (tileValido(existente) || baixarTile(ctx, z, x, y)) baixados++;
                feitos++;
                final int f = feitos;
                if (f % 10 == 0 || f == total) ui.post(() -> cb.progresso(f, total));
            }
            podarCache(ctx);
            final int b = baixados;
            BAIXANDO_OFFLINE.set(false);
            ui.post(() -> cb.terminou(b, total));
            rede.shutdown();
        });
    }

    /** Remove tiles vencidos e, se passar do teto, os mais antigos. */
    static void podarCache(Context ctx) {
        try {
            java.util.List<File> arquivos = new java.util.ArrayList<>();
            coletar(new File(ctx.getFilesDir(), "tiles-tomtom"), arquivos);
            long agora = System.currentTimeMillis();
            arquivos.removeIf(f -> {
                if (agora - f.lastModified() >= VALIDADE_MS) {
                    f.delete();
                    return true;
                }
                return false;
            });
            if (arquivos.size() > TETO_ARQUIVOS) {
                arquivos.sort((a, b) -> Long.compare(a.lastModified(), b.lastModified()));
                for (int i = 0; i < arquivos.size() - TETO_ARQUIVOS; i++) {
                    arquivos.get(i).delete();
                }
            }
        } catch (Exception ignorado) { }
    }

    private static void coletar(File dir, java.util.List<File> saida) {
        File[] filhos = dir.listFiles();
        if (filhos == null) return;
        for (File f : filhos) {
            if (f.isDirectory()) coletar(f, saida);
            else if (f.getName().endsWith(".png")) saida.add(f);
        }
    }
}
