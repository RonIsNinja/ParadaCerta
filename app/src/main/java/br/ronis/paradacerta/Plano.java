package br.ronis.paradacerta;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Regras compartilhadas: rota atual (dinâmica, escolhida pelo usuário),
 * paradas a cada ~2h SÓ em viagem longa, carro e abastecimento.
 *
 * v0.9: preferências de rota estilo Waze (evitar terra/areia ligado por
 * padrão, pedágio, balsa, vias principais), avisos de superfície/
 * pedágio/balsa guardados com a rota escolhida e interface sem textos
 * explicativos óbvios. Foto do painel abre a câmera e pede confirmação
 * manual do nível — sem leitura automática nesta versão.
 *
 * v0.7: parada genérica/estimada de versão antiga NUNCA é exibida como
 * parada (feedback do Ronis na v0.6: "Parada em Parada sugerida · km 126
 * — km 126, desvio de 0 km"). Rota longa guardada sem lugar real é
 * recalculada automaticamente ao abrir; sem internet, as paradas ficam
 * escondidas com aviso honesto e botão para recalcular.
 *
 * v0.6: endereço específico como destino, viagem curta útil (substituir
 * o Waze no dia a dia): instruções reais com nome de rua guardadas junto
 * da rota, chegada estimada e NENHUMA parada sugerida abaixo de ~2h.
 *
 * v0.5: paradas REAIS sobre a rota (feedback do Ronis na v0.4: paradas
 * fora da rota e sem nome de cidade). Cada pausa de ~2h procura posto/
 * restaurante/cidade de verdade no OpenStreetMap (Overpass, com reserva
 * Nominatim), perto da linha da rota, e guarda cidade, lugar e desvio
 * junto da rota em rota-atual.json — offline, continua valendo.
 * v0.4: destino buscado (Nominatim), rota calculada no OSRM e guardada;
 * sem rota salva, o padrão continua Horizonte→Novo Oriente.
 */
final class Plano {

    static class Ponto {
        final String nome;          // cidade/lugar exibido, ex.: "Canindé, CE"
        final String local;         // lugar concreto, ex.: "Posto Barzão" ("" se não há)
        final double km;            // km da rota onde a parada encaixa (projeção)
        final double desvioKm;      // distância do lugar até a linha da rota
        final String servicos;      // só o que consta no mapa aberto, sem inventar
        final boolean paradaSugerida;
        final boolean real;         // true = lugar real do OpenStreetMap
        final boolean buscada;      // true = busca de lugares já rodou (v0.7+)
        final double lat, lon;      // marcador: o lugar em si
        final double projLat, projLon; // ponto da rota mais perto do lugar
        Ponto(String n, String local, double k, double desvio, String s,
              boolean p, boolean real, boolean buscada,
              double la, double lo, double pla, double plo) {
            nome = n; this.local = local; km = k; desvioKm = desvio; servicos = s;
            paradaSugerida = p; this.real = real; this.buscada = buscada;
            lat = la; lon = lo; projLat = pla; projLon = plo;
        }
        /** Saída/chegada e pontos simples sobre a própria rota. */
        Ponto(String n, double k, String s, boolean p, double la, double lo) {
            this(n, "", k, 0, s, p, false, false, la, lo, la, lo);
        }
        /**
         * Parada genérica/estimada (v0.4 e anteriores, ou reserva sem
         * internet): sem cidade/lugar real. Nunca exibir como parada.
         */
        boolean generica() {
            if (!paradaSugerida) return false;
            String n = nome == null ? "" : nome.toLowerCase(Locale.US).trim();
            // sem lugar real confirmado nunca exibe, buscada ou não (v0.12);
            // real mas sem nome/cidade ("Parada no km X") também não
            if (!real) return true;
            return n.isEmpty() || n.contains("parada sugerida")
                || n.startsWith("parada no km");
        }
        /** Só parada com lugar real aparece no mapa, na lista e no aviso. */
        boolean exibivel() { return paradaSugerida && real && !generica(); }
    }

    /** Manobra real do OSRM (virar, sair, chegar), com nome de rua. */
    static class Manobra {
        final double km;            // km da rota onde a manobra acontece
        final String seta;          // ⬆ ↰ ↱ ⬅ ➡ 🏁
        final String texto;         // ex.: "Vire à direita na Rua X"
        final boolean chegada;
        Manobra(double km, String seta, String texto, boolean chegada) {
            this.km = km; this.seta = seta; this.texto = texto; this.chegada = chegada;
        }
    }

    /** Rota atual completa: geometria, distância, tempo, manobras e paradas. */
    static class RotaAtual {
        String origemNome = "", destinoNome = "";
        String origemEndereco = "", destinoEndereco = "";
        double origemLat, origemLon, destinoLat, destinoLon;
        double distanciaKm = 0, duracaoHoras = 0;
        double[][] pontos = new double[0][];
        // segurança da rota (v0.9): validado nas vias do OpenStreetMap
        double terraKm = -1;        // -1 = não verificado
        double viaPrincipalKm = 0;
        boolean pedagio = false, balsa = false;
        boolean superficieVerificada = false;
        String avisoRota = "";      // só aviso que exige atenção/decisão
        String viaResumo = "";      // vias principais, p/ comparar rotas
        double encaixeOrigemM = 0, encaixeDestinoM = 0; // snap na via do mapa
        List<Ponto> paradas = new ArrayList<>();
        List<Manobra> manobras = new ArrayList<>();
        boolean vazia() { return pontos.length < 2; }
        /** Parada a cada ~2h só faz sentido passando de ~2h de viagem. */
        boolean longa() { return duracaoHoras > 2.0; }
        /**
         * Rota longa sem paradas reais confirmadas (guardada por versão
         * antiga ou calculada sem internet): precisa recalcular as
         * paradas. Parada buscada e sem lugar mapeado (cidade do trecho,
         * aviso honesto) não dispara recálculo em loop.
         */
        boolean precisaRecalcularParadas() {
            if (vazia() || !longa()) return false;
            int alvos = alvosParada(this).size();
            if (alvos == 0) return false;
            int sugeridas = 0;
            for (Ponto ponto : paradas) {
                if (!ponto.paradaSugerida) continue;
                sugeridas++;
                // buscada e sem lugar: escondida com aviso, sem loop de
                // recálculo a cada abertura; botão manual continua (v0.12)
                if (ponto.generica() && !ponto.buscada) return true;
            }
            return sugeridas < alvos;
        }
        boolean temParadaExibivel() {
            for (Ponto ponto : paradas) if (ponto.exibivel()) return true;
            return false;
        }
        double velMedia() {
            return duracaoHoras > 0.05 ? distanciaKm / duracaoHoras : 62.0;
        }
    }

    private static RotaAtual cache = null;

    private Plano() {}

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("paradacerta", Context.MODE_PRIVATE);
    }

    // ---- preferências de rota (estilo Waze, padrões seguros) ----
    static boolean evitarTerra(SharedPreferences p) {
        return p.getBoolean("evitarTerra", true);
    }
    static boolean evitarPedagio(SharedPreferences p) {
        return p.getBoolean("evitarPedagio", false);
    }
    static boolean evitarBalsa(SharedPreferences p) {
        return p.getBoolean("evitarBalsa", false);
    }
    static boolean preferirViaPrincipal(SharedPreferences p) {
        return p.getBoolean("preferirViaPrincipal", true);
    }

    static RotaAtual rotaPadrao() {
        RotaAtual r = new RotaAtual();
        r.origemNome = "Horizonte, CE";
        r.destinoNome = "Novo Oriente, CE";
        r.origemLat = -4.098; r.origemLon = -38.515;
        r.destinoLat = -5.534; r.destinoLon = -40.773;
        r.distanciaKm = 426;
        r.duracaoHoras = 426 / 62.0;
        r.pontos = RotaData.PONTOS;
        // sem parada "de cidade" inventada: as paradas reais são
        // recalculadas ao abrir (precisaRecalcularParadas)
        r.paradas.add(new Ponto("Horizonte, CE (saída)", 0,
            "🏁 saída", false, -4.098, -38.515));
        r.paradas.add(new Ponto("Novo Oriente, CE (chegada)", 426,
            "🏁 destino", false, -5.534, -40.773));
        return r;
    }

    static synchronized RotaAtual rotaAtual(Context ctx) {
        if (cache != null) return cache;
        SharedPreferences p = prefs(ctx);
        if (p.getBoolean("rotaLimpa", false)) {
            RotaAtual r = new RotaAtual();
            r.origemNome = p.getString("origemNome", "Minha posição");
            cache = r;
            return r;
        }
        File f = new File(ctx.getFilesDir(), "rota-atual.json");
        if (f.exists()) {
            try {
                byte[] dados = new byte[(int) f.length()];
                try (FileInputStream in = new FileInputStream(f)) {
                    int lidos = 0;
                    while (lidos < dados.length) {
                        int n = in.read(dados, lidos, dados.length - lidos);
                        if (n < 0) break;
                        lidos += n;
                    }
                }
                JSONObject j = new JSONObject(new String(dados, StandardCharsets.UTF_8));
                RotaAtual r = new RotaAtual();
                r.origemNome = j.optString("origemNome", "");
                r.destinoNome = j.optString("destinoNome", "");
                r.origemEndereco = j.optString("origemEndereco", "");
                r.destinoEndereco = j.optString("destinoEndereco", "");
                r.origemLat = j.optDouble("origemLat"); r.origemLon = j.optDouble("origemLon");
                r.destinoLat = j.optDouble("destinoLat"); r.destinoLon = j.optDouble("destinoLon");
                r.distanciaKm = j.optDouble("distanciaKm");
                r.duracaoHoras = j.optDouble("duracaoHoras");
                r.terraKm = j.optDouble("terraKm", -1);
                r.viaPrincipalKm = j.optDouble("viaPrincipalKm", 0);
                r.pedagio = j.optBoolean("pedagio", false);
                r.balsa = j.optBoolean("balsa", false);
                r.superficieVerificada = j.optBoolean("superficieVerificada", false);
                r.avisoRota = j.optString("avisoRota", "");
                r.viaResumo = j.optString("viaResumo", "");
                r.encaixeOrigemM = j.optDouble("encaixeOrigemM", 0);
                r.encaixeDestinoM = j.optDouble("encaixeDestinoM", 0);
                JSONArray pts = j.getJSONArray("pontos");
                r.pontos = new double[pts.length()][2];
                for (int i = 0; i < pts.length(); i++) {
                    JSONArray par = pts.getJSONArray(i);
                    r.pontos[i][0] = par.getDouble(0);
                    r.pontos[i][1] = par.getDouble(1);
                }
                JSONArray par = j.optJSONArray("paradas");
                if (par != null) for (int i = 0; i < par.length(); i++) {
                    JSONObject o = par.getJSONObject(i);
                    double la = o.optDouble("lat"), lo = o.optDouble("lon");
                    r.paradas.add(new Ponto(o.optString("nome"), o.optString("local"),
                        o.optDouble("km"), o.optDouble("desvioKm"),
                        o.optString("servicos"), o.optBoolean("parada"),
                        o.optBoolean("real"), o.optBoolean("buscada"), la, lo,
                        o.optDouble("projLat", la), o.optDouble("projLon", lo)));
                }
                JSONArray man = j.optJSONArray("manobras");
                if (man != null) for (int i = 0; i < man.length(); i++) {
                    JSONObject o = man.getJSONObject(i);
                    r.manobras.add(new Manobra(o.optDouble("km"),
                        o.optString("seta", "⬆"), o.optString("texto"),
                        o.optBoolean("chegada")));
                }
                if (!r.vazia()) { cache = r; return r; }
            } catch (Exception ignorado) { }
            // arquivo existia mas está corrompido/vazio: NÃO ressuscita a
            // rota padrão de 426 km (v0.12); preserva nomes das prefs
            RotaAtual vazia = new RotaAtual();
            vazia.origemNome = p.getString("origemNome", "Minha posição");
            vazia.destinoNome = p.getString("destinoNome", "");
            cache = vazia;
            return cache;
        }
        cache = rotaPadrao();
        return cache;
    }

    static synchronized void salvarRota(Context ctx, RotaAtual r) {
        cache = r;
        prefs(ctx).edit()
            .putBoolean("rotaLimpa", false)
            .putString("origemNome", r.origemNome)
            .putString("destinoNome", r.destinoNome)
            .putString("origem", r.origemNome)
            .putString("destino", r.destinoNome)
            .apply();
        try {
            JSONObject j = new JSONObject();
            j.put("origemNome", r.origemNome);
            j.put("destinoNome", r.destinoNome);
            j.put("origemEndereco", r.origemEndereco);
            j.put("destinoEndereco", r.destinoEndereco);
            j.put("origemLat", r.origemLat); j.put("origemLon", r.origemLon);
            j.put("destinoLat", r.destinoLat); j.put("destinoLon", r.destinoLon);
            j.put("distanciaKm", r.distanciaKm);
            j.put("duracaoHoras", r.duracaoHoras);
            j.put("terraKm", r.terraKm);
            j.put("viaPrincipalKm", r.viaPrincipalKm);
            j.put("pedagio", r.pedagio);
            j.put("balsa", r.balsa);
            j.put("superficieVerificada", r.superficieVerificada);
            j.put("avisoRota", r.avisoRota);
            j.put("viaResumo", r.viaResumo);
            j.put("encaixeOrigemM", r.encaixeOrigemM);
            j.put("encaixeDestinoM", r.encaixeDestinoM);
            JSONArray pts = new JSONArray();
            for (double[] pt : r.pontos) {
                JSONArray par = new JSONArray();
                par.put(pt[0]); par.put(pt[1]);
                pts.put(par);
            }
            j.put("pontos", pts);
            JSONArray par = new JSONArray();
            for (Ponto ponto : r.paradas) {
                JSONObject o = new JSONObject();
                o.put("nome", ponto.nome); o.put("local", ponto.local);
                o.put("km", ponto.km); o.put("desvioKm", ponto.desvioKm);
                o.put("servicos", ponto.servicos); o.put("parada", ponto.paradaSugerida);
                o.put("real", ponto.real); o.put("buscada", ponto.buscada);
                o.put("lat", ponto.lat); o.put("lon", ponto.lon);
                o.put("projLat", ponto.projLat); o.put("projLon", ponto.projLon);
                par.put(o);
            }
            j.put("paradas", par);
            JSONArray man = new JSONArray();
            for (Manobra m : r.manobras) {
                JSONObject o = new JSONObject();
                o.put("km", m.km); o.put("seta", m.seta);
                o.put("texto", m.texto); o.put("chegada", m.chegada);
                man.put(o);
            }
            j.put("manobras", man);
            File destino = new File(ctx.getFilesDir(), "rota-atual.json");
            File tmp = new File(ctx.getFilesDir(), "rota-atual.json.tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                out.write(j.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(destino)) { tmp.delete(); }
        } catch (Exception ignorado) { }
    }

    static synchronized void limparRota(Context ctx) {
        RotaAtual r = new RotaAtual();
        r.origemNome = prefs(ctx).getString("origemNome", "Minha posição");
        cache = r;
        prefs(ctx).edit().putBoolean("rotaLimpa", true).putString("destinoNome", "").apply();
    }

    /**
     * Kms da rota onde cai cada pausa de ~2h (sem encostar na chegada).
     * Viagem de até ~2h NÃO tem parada sugerida: é navegação do dia a dia.
     */
    static List<Double> alvosParada(RotaAtual r) {
        List<Double> alvos = new ArrayList<>();
        if (!r.longa()) return alvos;
        double passoKm = Math.max(40, 2.0 * r.velMedia());
        double[] acumulado = kmAcumulado(r.pontos);
        double total = acumulado.length > 0 ? acumulado[acumulado.length - 1] : r.distanciaKm;
        for (double kmAlvo = passoKm; kmAlvo < total - 25; kmAlvo += passoKm) {
            alvos.add(kmAlvo);
        }
        return alvos;
    }

    /**
     * Reserva quando não deu para buscar lugares reais (sem internet):
     * SÓ saída e chegada. Nenhuma parada genérica/estimada é criada —
     * a tela avisa que precisa recalcular e o recálculo automático
     * tenta de novo ao abrir com internet.
     */
    static List<Ponto> gerarParadas(RotaAtual r) {
        List<Ponto> lista = new ArrayList<>();
        lista.add(new Ponto(r.origemNome + " (saída)", 0, "🏁 saída", false,
            r.origemLat, r.origemLon));
        lista.add(new Ponto(r.destinoNome + " (chegada)", r.distanciaKm,
            "🏁 destino", false, r.destinoLat, r.destinoLon));
        return lista;
    }

    // ---- recálculo automático das paradas de rota antiga/sem lugar ----
    private static final ExecutorService REDE_PARADAS =
        Executors.newSingleThreadExecutor();
    private static boolean recalculandoParadas = false;
    private static long ultimaTentativaParadas = 0;

    static synchronized boolean recalculandoParadas() {
        return recalculandoParadas;
    }

    /**
     * Se a rota guardada é longa e está sem paradas reais, busca os
     * lugares de verdade (sem mexer na rota) e salva. Sem internet, não
     * grava nada: as paradas seguem escondidas com aviso, e a próxima
     * abertura tenta de novo (no máximo uma tentativa a cada 30 s).
     * O callback roda na thread principal, tenha dado certo ou não.
     */
    static void recalcularParadasSePreciso(Context ctx, Runnable aoTerminar) {
        RotaAtual rota = rotaAtual(ctx);
        if (!rota.precisaRecalcularParadas()) return;
        synchronized (Plano.class) {
            long agora = System.currentTimeMillis();
            if (recalculandoParadas || agora - ultimaTentativaParadas < 30000) {
                return;
            }
            recalculandoParadas = true;
            ultimaTentativaParadas = agora;
        }
        Context app = ctx.getApplicationContext();
        Handler principal = new Handler(Looper.getMainLooper());
        REDE_PARADAS.execute(() -> {
            boolean ok = false;
            try {
                List<Ponto> novas = Rede.buscarParadasReais(rota);
                // só grava se a busca realmente respondeu: pelo menos uma
                // parada com lugar real ou cidade do trecho nomeada
                for (Ponto ponto : novas) {
                    if (ponto.paradaSugerida && ponto.buscada) { ok = true; break; }
                }
                if (ok) {
                    rota.paradas = novas;
                    salvarRota(app, rota);
                }
            } catch (Exception ignorado) {
                // sem internet: nada é gravado, aviso honesto continua
            }
            synchronized (Plano.class) { recalculandoParadas = false; }
            if (aoTerminar != null) principal.post(aoTerminar);
        });
    }

    /**
     * Projeta um lugar sobre a linha da rota.
     * Retorna {kmNaRota, distanciaAteARotaKm, projLat, projLon}.
     */
    static double[] projetarNaRota(double[][] pontos, double[] acumulado,
                                   double lat, double lon) {
        double cosLat = Math.cos(Math.toRadians(lat));
        double px = lon * 111320 * cosLat, py = lat * 110540;
        double melhorDist2 = Double.MAX_VALUE, melhorKm = 0;
        double projLat = lat, projLon = lon;
        for (int i = 0; i < pontos.length - 1; i++) {
            double ax = pontos[i][1] * 111320 * cosLat;
            double ay = pontos[i][0] * 110540;
            double bx = pontos[i + 1][1] * 111320 * cosLat;
            double by = pontos[i + 1][0] * 110540;
            double dx = bx - ax, dy = by - ay;
            double comp2 = dx * dx + dy * dy;
            double t = comp2 == 0 ? 0 : ((px - ax) * dx + (py - ay) * dy) / comp2;
            t = Math.max(0, Math.min(1, t));
            double qx = ax + t * dx, qy = ay + t * dy;
            double dist2 = (px - qx) * (px - qx) + (py - qy) * (py - qy);
            if (dist2 < melhorDist2) {
                melhorDist2 = dist2;
                projLat = pontos[i][0] + t * (pontos[i + 1][0] - pontos[i][0]);
                projLon = pontos[i][1] + t * (pontos[i + 1][1] - pontos[i][1]);
                melhorKm = acumulado[i] + t * (acumulado[i + 1] - acumulado[i]);
            }
        }
        return new double[]{melhorKm, Math.sqrt(melhorDist2) / 1000.0, projLat, projLon};
    }

    static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
            + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
            * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    static double[] kmAcumulado(double[][] pontos) {
        double[] km = new double[pontos.length];
        for (int i = 1; i < pontos.length; i++) {
            km[i] = km[i - 1] + haversineKm(
                pontos[i - 1][0], pontos[i - 1][1], pontos[i][0], pontos[i][1]);
        }
        return km;
    }

    static double[] posicaoNoKm(double[][] pontos, double[] acumulado, double kmAlvo) {
        for (int i = 1; i < pontos.length; i++) {
            if (acumulado[i] >= kmAlvo) {
                double trecho = acumulado[i] - acumulado[i - 1];
                double t = trecho <= 0 ? 0 : (kmAlvo - acumulado[i - 1]) / trecho;
                return new double[]{
                    pontos[i - 1][0] + t * (pontos[i][0] - pontos[i - 1][0]),
                    pontos[i - 1][1] + t * (pontos[i][1] - pontos[i - 1][1])};
            }
        }
        return pontos[pontos.length - 1];
    }

    // ---- favoritos rápidos: casa e trabalho ----
    static String favoritoNome(SharedPreferences p, String qual) {
        return p.getString("fav" + qual + "Nome", "");
    }
    static String favoritoEndereco(SharedPreferences p, String qual) {
        return p.getString("fav" + qual + "Endereco", "");
    }
    static boolean temFavorito(SharedPreferences p, String qual) {
        return !favoritoNome(p, qual).isEmpty();
    }

    /** Hora estimada de chegada (agora + tempo restante), ex.: "12:42". */
    static String chegadaEstimada(double horasRestantes) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.add(java.util.Calendar.MINUTE, (int) Math.round(horasRestantes * 60));
        return String.format(Locale.US, "%02d:%02d",
            c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE));
    }

    static double numero(String texto, double padrao) {
        try { return Double.parseDouble(texto.replace(",", ".")); }
        catch (Exception e) { return padrao; }
    }

    static double consumo(SharedPreferences p) {
        return Math.max(1, numero(p.getString("consumo", "12"), 12));
    }

    static double tanque(SharedPreferences p) {
        return Math.max(1, numero(p.getString("tanque", "44"), 44));
    }

    static int nivelTanque(SharedPreferences p) {
        return Math.max(0, Math.min(100, p.getInt("nivel", 100)));
    }

    static double litrosSaida(SharedPreferences p) {
        return tanque(p) * nivelTanque(p) / 100.0;
    }

    /** Atualiza o nível e marca QUANDO — é o que permite perguntar depois. */
    static void definirNivel(SharedPreferences p, int percentual) {
        p.edit().putInt("nivel", Math.max(0, Math.min(100, percentual)))
            .putLong("nivelAtualizadoEm", System.currentTimeMillis()).apply();
    }

    /** Nível velho engana a autonomia: >3 dias (ou nunca) = desatualizado. */
    static boolean tanqueDesatualizado(SharedPreferences p) {
        long quando = p.getLong("nivelAtualizadoEm", 0);
        return quando == 0
            || System.currentTimeMillis() - quando > 3L * 24 * 3600 * 1000;
    }

    static String idadeNivel(SharedPreferences p) {
        long quando = p.getLong("nivelAtualizadoEm", 0);
        if (quando == 0) return "nunca atualizado";
        long dias = (System.currentTimeMillis() - quando) / (24L * 3600 * 1000);
        if (dias == 0) return "atualizado hoje";
        if (dias == 1) return "atualizado ontem";
        return "atualizado há " + dias + " dias";
    }

    /** Tanque baixo: nível <= 1/4 ou autonomia não cobre a rota + reserva. */
    static boolean tanqueBaixo(SharedPreferences p, double kmRestantes) {
        return nivelTanque(p) <= 25
            || autonomiaSaidaKm(p) < kmRestantes + 30;
    }

    // ---- destinos recentes (um toque, como no Waze) ----
    static class Recente {
        final String nome, endereco; final double lat, lon;
        Recente(String n, String e, double la, double lo) {
            nome = n; endereco = e; lat = la; lon = lo;
        }
    }

    static List<Recente> recentes(SharedPreferences p) {
        List<Recente> lista = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(p.getString("recentes", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                lista.add(new Recente(o.optString("nome"), o.optString("endereco"),
                    o.optDouble("lat"), o.optDouble("lon")));
            }
        } catch (Exception ignorado) { }
        return lista;
    }

    static void guardarRecente(SharedPreferences p, String nome, String endereco,
                               double lat, double lon) {
        try {
            JSONArray arr = new JSONArray();
            JSONObject novo = new JSONObject();
            novo.put("nome", nome); novo.put("endereco", endereco);
            novo.put("lat", lat); novo.put("lon", lon);
            arr.put(novo);
            for (Recente r : recentes(p)) {
                if (arr.length() >= 5) break;
                if (Math.abs(r.lat - lat) < 0.0005 && Math.abs(r.lon - lon) < 0.0005) {
                    continue;
                }
                JSONObject o = new JSONObject();
                o.put("nome", r.nome); o.put("endereco", r.endereco);
                o.put("lat", r.lat); o.put("lon", r.lon);
                arr.put(o);
            }
            p.edit().putString("recentes", arr.toString()).apply();
        } catch (Exception ignorado) { }
    }

    static double autonomiaSaidaKm(SharedPreferences p) {
        return litrosSaida(p) * consumo(p);
    }

    static double autonomiaRestanteKm(SharedPreferences p, double kmPercorridoNaRota) {
        double litros = litrosSaida(p) - Math.max(0, kmPercorridoNaRota) / consumo(p);
        return Math.max(0, litros * consumo(p));
    }

    static Ponto proximaParada(RotaAtual rota, double kmPercorridoNaRota) {
        for (Ponto ponto : rota.paradas) {
            if (ponto.exibivel() && ponto.km > kmPercorridoNaRota + 0.5) return ponto;
        }
        return rota.paradas.isEmpty() ? null : rota.paradas.get(rota.paradas.size() - 1);
    }

    static String formatarDistancia(double km) {
        if (km < 0.95) return Math.round(km * 1000) + " m";
        if (km < 10) return String.format(Locale.US, "%.1f km", km).replace(".", ",");
        return Math.round(km) + " km";
    }

    static String formatarDuracao(double horas) {
        int h = (int) horas;
        int m = (int) Math.round((horas - h) * 60);
        if (m == 60) { h++; m = 0; }
        if (h == 0) return m + " min";
        return h + "h" + String.format(Locale.US, "%02d", m);
    }

    static String resumo(Context ctx) {
        SharedPreferences p = prefs(ctx);
        RotaAtual rota = rotaAtual(ctx);
        if (rota.vazia()) {
            return "Nenhuma rota escolhida.\n\nNa tela do Mapa, toque em "
                + "“Para onde você vai?” e busque o destino.";
        }
        double cons = consumo(p);
        double autonomia = autonomiaSaidaKm(p);
        double litrosViagem = rota.distanciaKm / cons;
        StringBuilder sb = new StringBuilder();
        sb.append(rota.origemNome).append(" → ").append(rota.destinoNome).append("\n");
        if (!rota.destinoEndereco.isEmpty()
                && !rota.destinoEndereco.equals(rota.destinoNome)) {
            sb.append("🏁 ").append(rota.destinoEndereco).append("\n");
        }
        sb.append("📏 ").append(formatarDistancia(rota.distanciaKm)).append(" · ⏱ ~")
          .append(formatarDuracao(rota.duracaoHoras))
          .append(" · chegada às ")
          .append(chegadaEstimada(rota.duracaoHoras)).append("\n");
        if (!rota.viaResumo.isEmpty()) {
            sb.append("🛣️ ").append(rota.viaResumo).append("\n");
        }
        if (!rota.avisoRota.isEmpty()) {
            sb.append(rota.avisoRota).append("\n");
        }
        sb.append("⛽ Consumo estimado: ")
          .append(String.format(Locale.US, "%.1f", litrosViagem).replace(".", ","))
          .append(" litros\n");
        sb.append("🔋 Autonomia ao sair: ").append(Math.round(autonomia))
          .append(" km (")
          .append(String.format(Locale.US, "%.1f", litrosSaida(p)).replace(".", ","))
          .append(" L no tanque)\n\n");
        if (autonomia >= rota.distanciaKm + 60) {
            sb.append("✅ Dá para ir sem abastecer, com folga.");
        } else if (autonomia >= rota.distanciaKm) {
            sb.append("⚠️ Chega no limite. Abasteça no caminho para não passar aperto.");
        } else {
            Ponto melhor = null;
            for (Ponto ponto : rota.paradas) {
                if (ponto.exibivel() && ponto.km <= autonomia - 50) melhor = ponto;
            }
            sb.append("⛽ Você NÃO chega sem abastecer. ");
            if (melhor != null) {
                sb.append("Bom momento para abastecer: ").append(melhor.nome)
                  .append(", km ").append(Math.round(melhor.km))
                  .append(", antes de entrar na reserva. Complete o tanque ali.");
            } else if (!rota.longa()) {
                sb.append("Abasteça antes de sair ou num posto do caminho.");
            } else {
                sb.append("Abasteça logo no começo da rota, antes da reserva.");
            }
        }
        return sb.toString();
    }
}
