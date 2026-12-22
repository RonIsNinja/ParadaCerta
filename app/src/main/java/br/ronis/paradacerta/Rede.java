package br.ronis.paradacerta;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Rede aberta, sem chave: busca de ENDEREÇO no Nominatim/OpenStreetMap,
 * rotas reais com instruções de rua e PARADAS REAIS sobre a rota em
 * viagem longa (v0.5/v0.6).
 *
 * v0.9: rotas alternativas estilo Waze para a pessoa escolher antes de
 * iniciar. Candidatas do OSRM e do Valhalla (custo de carro com
 * exclude_unpaved/use_tolls/use_ferry/use_highways conforme as
 * configurações), validadas via a superfície das vias do OpenStreetMap
 * (trace_attributes do Valhalla; reserva Overpass com surface/tracktype/
 * highway=track/path/toll/route=ferry ao longo da polyline). Terra/areia
 * relevante nunca é recomendada com "evitar terra" ligado: a alternativa
 * pavimentada vem primeiro, mesmo um pouco mais longa, e a de terra só
 * entra como opção avisada.
 *
 * v0.8: busca de lugar conhecido à altura de Waze/Google/Uber —
 * base LOCAL de lugares que faltam no mapa aberto ou trocaram de nome
 * (LugaresConhecidos, começando pela PACE — Planta Automotiva do
 * Ceará, BR-116, Horizonte/CE, antiga fábrica da Troller): nome
 * completo, sigla, nome antigo, sem acento e ordem trocada acham no
 * topo, sem selo de aproximado, inclusive offline.
 *
 * v0.7: parada genérica de versão antiga nunca é exibida; rota longa
 * guardada sem lugar real tem as paradas recalculadas ao abrir
 * (Plano.recalcularParadasSePreciso). Busca de lugares ganhou espelho
 * da Overpass e segunda passada mais larga no Nominatim para a rota
 * longa nova sempre sair com paradas reais nomeadas.
 *
 * v0.6: destino pode ser rua com número, bairro ou lugar conhecido
 * (busca livre + estruturada, endereço completo no resultado);
 * viagem curta é navegação do dia a dia, sem parada sugerida.
 *
 * Paradas: para cada pausa de ~2h, procura posto/restaurante/cidade de
 * verdade no OpenStreetMap perto da linha da rota — primeiro na Overpass
 * API; se ela estiver fora do ar, na busca do Nominatim. O marcador fica
 * no lugar real, com nome da cidade e o desvio até a rota. Se não achar
 * nada mapeado, diz isso honestamente e usa o ponto da rota.
 * Erros de busca/rota viram mensagem clara em pt-BR e nunca apagam a
 * rota que já estava guardada.
 */
final class Rede {

    static class Lugar {
        final String nome;      // curto, p/ barra do mapa: "Av. Beira Mar, 1000"
        final String detalhe;   // endereço completo formatado
        final String tipo;      // house, road, city, amenity... (ícone na busca)
        final double lat, lon;
        boolean aproximado = false; // veio de variação, não do nome exato
        int pontosBase = 0;         // base local conhecida: fica no topo
        Lugar(String n, String d, String t, double la, double lo) {
            nome = n; detalhe = d; tipo = t; lat = la; lon = lo;
        }
        String chave() { return String.format(Locale.US, "%.5f,%.5f", lat, lon); }
    }

    static class Erro extends Exception {
        Erro(String msg) { super(msg); }
    }

    private Rede() {}

    private static String requisitar(String url, String corpoPost,
                                     int timeoutLeituraMs) throws Erro {
        return requisitar(url, corpoPost, timeoutLeituraMs,
            "application/x-www-form-urlencoded; charset=UTF-8");
    }

    private static String requisitar(String url, String corpoPost,
                                     int timeoutLeituraMs, String tipoConteudo)
            throws Erro {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(timeoutLeituraMs);
            conn.setRequestProperty("User-Agent",
                "ParadaCerta/0.12 (Android; app pessoal de navegação e viagem longa)");
            conn.setRequestProperty("Accept-Language", "pt-BR");
            if (corpoPost != null) {
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", tipoConteudo);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(corpoPost.getBytes(StandardCharsets.UTF_8));
                }
            }
            int codigo = conn.getResponseCode();
            if (codigo != 200) {
                throw new Erro("O serviço de mapas respondeu com erro ("
                    + codigo + "). Tente de novo em instantes.");
            }
            StringBuilder sb = new StringBuilder();
            try (InputStream in = conn.getInputStream();
                 BufferedReader leitor = new BufferedReader(
                     new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String linha;
                while ((linha = leitor.readLine()) != null) sb.append(linha);
            }
            return sb.toString();
        } catch (Erro e) {
            throw e;
        } catch (Exception e) {
            throw new Erro("Sem internet ou conexão fraca. "
                + "A rota guardada continua valendo; tente buscar de novo "
                + "quando houver sinal ou Wi-Fi.");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String get(String url) throws Erro {
        return requisitar(url, null, 20000);
    }

    private static String postJson(String url, JSONObject corpo, int timeoutMs)
            throws Erro {
        return requisitar(url, corpo.toString(), timeoutMs,
            "application/json; charset=UTF-8");
    }

    private static void dormir(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignorado) {}
    }

    // Nominatim pede no máximo 1 requisição por segundo: respeitar.
    private static long ultimaNominatim = 0;
    private static synchronized void esperarNominatim() {
        long espera = 1100 - (System.currentTimeMillis() - ultimaNominatim);
        if (espera > 0) {
            try { Thread.sleep(espera); } catch (InterruptedException ignorado) {}
        }
        ultimaNominatim = System.currentTimeMillis();
    }

    /**
     * Busca ENDEREÇO no Brasil: rua com número, bairro, cidade ou lugar
     * conhecido. Combina busca livre e busca estruturada do Nominatim
     * (rua/cidade/estado separados), com endereço completo no resultado.
     *
     * v0.7: lugar conhecido que não consta com o nome exato (ex.:
     * "planta automotiva do Ceará", que no OpenStreetMap não existe com
     * esse nome) não volta mais só "não achei": tenta variações — sem
     * acento, termos principais, sinônimos (planta/fábrica/indústria),
     * com cidade/estado e na região da posição atual — e devolve
     * resultados APROXIMADOS marcados como aproximados, para conferir.
     * Roda fora da thread principal.
     */
    static List<Lugar> buscar(String termo) throws Erro {
        return buscar(termo, Double.NaN, Double.NaN);
    }

    static List<Lugar> buscar(String termo, double gpsLat, double gpsLon)
            throws Erro {
        return buscar(termo, gpsLat, gpsLon, "");
    }

    static List<Lugar> buscar(String termo, double gpsLat, double gpsLon,
                              String tomtomKey) throws Erro {
        List<Lugar> lugares = new ArrayList<>();
        Set<String> vistos = new HashSet<>();
        Erro ultimoErro = null;
        // 0) base local de lugares conhecidos (v0.8): nome completo,
        // sigla ou nome antigo casando forte volta na hora, no topo e
        // sem selo de aproximado — inclusive sem internet. É assim que
        // "planta automotiva do Ceará" e "PACE" acham a PACE mesmo o
        // nome novo ainda não constando no OpenStreetMap.
        List<LugaresConhecidos.LugarLocal> locais =
            LugaresConhecidos.buscar(termo);
        for (LugaresConhecidos.LugarLocal local : locais) {
            Lugar lugar = new Lugar(local.nome, local.detalhe, local.tipo,
                local.lat, local.lon);
            lugar.pontosBase = 100 + local.pontos / 10;
            lugares.add(lugar);
            vistos.add(lugar.chave());
            vistos.add(semAcento(local.nome) + "@"
                + String.format(Locale.US, "%.3f,%.3f", local.lat, local.lon));
        }
        if (!locais.isEmpty() && locais.get(0).pontos >= 850) {
            return lugares; // casamento forte: não precisa da rede
        }
        // TomTom (fonte principal quando há chave gratuita configurada);
        // sem chave ou se ela falhar, segue na reserva aberta e avisa.
        if (tomtomKey != null && !tomtomKey.trim().isEmpty()) {
            try {
                List<Lugar> tomtom = buscarTomTom(termo, gpsLat, gpsLon,
                    tomtomKey.trim());
                for (Lugar lugar : tomtom) {
                    if (vistos.add(lugar.chave())) lugares.add(lugar);
                }
                if (!lugares.isEmpty() && temResultadoBom(termo, lugares)) {
                    ordenarResultados(termo, lugares, gpsLat, gpsLon);
                    return lugares.size() > 10
                        ? new ArrayList<>(lugares.subList(0, 10)) : lugares;
                }
            } catch (Exception e) {
                ultimoAvisoFonte = "TomTom não respondeu; usando mapa aberto.";
            }
        }
        // 1) estruturada, quando o texto parece endereço (rua, número, cidade)
        String[] estruturada = interpretarEndereco(termo);
        if (estruturada != null) {
            try {
                StringBuilder url = new StringBuilder(
                    "https://nominatim.openstreetmap.org/search"
                    + "?format=jsonv2&limit=8&countrycodes=br&addressdetails=1"
                    + "&accept-language=pt-BR&street="
                    + URLEncoder.encode(estruturada[0], "UTF-8"));
                if (!estruturada[1].isEmpty()) {
                    url.append("&city=").append(URLEncoder.encode(estruturada[1], "UTF-8"));
                }
                if (!estruturada[2].isEmpty()) {
                    url.append("&state=").append(URLEncoder.encode(estruturada[2], "UTF-8"));
                }
                esperarNominatim();
                adicionarResultados(lugares, vistos, new JSONArray(get(url.toString())));
            } catch (Erro e) {
                ultimoErro = e;
            } catch (Exception ignorado) { }
        }
        // 2) livre: pega lugar conhecido, bairro e o que a estruturada perdeu
        try {
            buscarLivre(termo, null, lugares, vistos);
        } catch (Erro e) {
            ultimoErro = e;
        }

        // 3) nome exato não consta / resultado fraco: variações aproximadas
        if (!temResultadoBom(termo, lugares)) {
            for (String[] variacao : variacoes(termo)) {
                if (lugares.size() >= 12) break;
                try {
                    int antes = lugares.size();
                    buscarLivre(variacao[0],
                        "regiao".equals(variacao[1]) ? viewboxRegiao(gpsLat, gpsLon)
                                                     : null,
                        lugares, vistos);
                    for (int i = antes; i < lugares.size(); i++) {
                        lugares.get(i).aproximado = true;
                    }
                } catch (Erro e) {
                    ultimoErro = e;
                    break; // sem internet: não adianta insistir nas variações
                }
            }
            // resultado da busca exata mas sem relação com o termo também
            // é aproximado: não fingir que é o lugar procurado
            for (Lugar lugar : lugares) {
                int pontos = pontuar(termo, lugar);
                if (pontos < 4) lugar.aproximado = true;
                // variação achou o lugar de verdade (nome distintivo bate):
                // não precisa do selo de aproximado
                else if (pontos >= 12) lugar.aproximado = false;
            }
        }

        ordenarResultados(termo, lugares, gpsLat, gpsLon);
        if (lugares.size() > 10) lugares = new ArrayList<>(lugares.subList(0, 10));

        if (lugares.isEmpty()) {
            if (ultimoErro != null) throw ultimoErro;
            throw new Erro("Não achei \u201c" + termo + "\u201d nem por nome "
                + "parecido — pode ser que esse lugar não conste no mapa "
                + "aberto (OpenStreetMap) com esse nome. Tente o nome antigo "
                + "ou mais conhecido, a cidade/bairro próximo, ou rua e "
                + "número com a cidade, ex.: \u201cAvenida Beira Mar, 1000, "
                + "Fortaleza\u201d.");
        }
        return lugares;
    }

    /** Busca TomTom (chave gratuita do usuário, sem cartão embutido). */
    private static List<Lugar> buscarTomTom(String termo, double gpsLat,
                                            double gpsLon, String chave)
            throws Exception {
        StringBuilder url = new StringBuilder(
            "https://api.tomtom.com/search/2/search/")
            .append(URLEncoder.encode(termo, "UTF-8"))
            .append(".json?key=").append(URLEncoder.encode(chave, "UTF-8"))
            .append("&countrySet=BR&limit=10&language=pt-BR");
        if (!Double.isNaN(gpsLat)) {
            url.append(String.format(Locale.US, "&lat=%f&lon=%f", gpsLat, gpsLon));
        }
        JSONObject j = new JSONObject(get(url.toString()));
        JSONArray resultados = j.optJSONArray("results");
        List<Lugar> lugares = new ArrayList<>();
        if (resultados == null) return lugares;
        for (int i = 0; i < resultados.length(); i++) {
            JSONObject r = resultados.getJSONObject(i);
            JSONObject pos = r.optJSONObject("position");
            if (pos == null) continue;
            JSONObject end = r.optJSONObject("address");
            JSONObject poi = r.optJSONObject("poi");
            String nome = poi != null ? poi.optString("name", "") : "";
            String rua = end == null ? "" : end.optString("streetName", "");
            String numero = end == null ? "" : end.optString("streetNumber", "");
            if (nome.isEmpty()) {
                nome = numero.isEmpty() ? rua : rua + ", " + numero;
            }
            if (nome.isEmpty()) nome = termo;
            String detalhe = end == null ? ""
                : end.optString("freeformAddress", "");
            String tipo = r.optString("type", "");
            lugares.add(new Lugar(nome, detalhe,
                tipo.equals("POI") ? "amenity" : "road",
                pos.getDouble("lat"), pos.getDouble("lon")));
        }
        return lugares;
    }

    private static void buscarLivre(String termo, String viewbox,
                                    List<Lugar> lugares, Set<String> vistos)
            throws Erro {
        for (int tentativa = 0; tentativa < 2; tentativa++) {
            esperarNominatim();
            try {
                String url = "https://nominatim.openstreetmap.org/search"
                    + "?format=jsonv2&limit=10&countrycodes=br&addressdetails=1"
                    + "&accept-language=pt-BR"
                    + (viewbox == null ? "" : "&bounded=1&viewbox=" + viewbox)
                    + "&q=" + URLEncoder.encode(termo, "UTF-8");
                adicionarResultados(lugares, vistos, new JSONArray(get(url)));
                return;
            } catch (Erro e) {
                if (tentativa == 1) throw e;
                dormir(2500); // serviço aberto oscilou: espera e tenta de novo
            } catch (Exception ignorado) {
                return;
            }
        }
    }

    /** Caixa de ~1 grau ao redor da posição: busca só na região. */
    private static String viewboxRegiao(double gpsLat, double gpsLon) {
        if (Double.isNaN(gpsLat) || Double.isNaN(gpsLon)) return null;
        return String.format(Locale.US, "%f,%f,%f,%f",
            gpsLon - 0.55, gpsLat + 0.55, gpsLon + 0.55, gpsLat - 0.55);
    }

    private static final Set<String> PARADAS_BUSCA = new HashSet<>(
        java.util.Arrays.asList("do", "da", "de", "dos", "das", "em", "no",
            "na", "nos", "nas", "ao", "aos", "um", "uma", "o", "a", "os",
            "as", "e", "para", "por", "com", "sem", "the", "of"));

    static String semAcento(String texto) {
        return java.text.Normalizer.normalize(texto,
                java.text.Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }

    /** Palavras que identificam o lugar (sem acento, sem palavra vazia). */
    private static List<String> termosPrincipais(String termo) {
        List<String> termos = new ArrayList<>();
        for (String palavra : semAcento(termo).split("[^a-z0-9]+")) {
            if (palavra.length() >= 3 && !PARADAS_BUSCA.contains(palavra)
                    && !termos.contains(palavra)) {
                termos.add(palavra);
            }
        }
        return termos;
    }

    /**
     * Variações para lugar que não consta com o nome exato:
     * {consulta, "" ou "regiao"}. Ex.: "planta automotiva do Ceará" vira
     * "automotiva ceara", "fabrica automotiva ceara", "industria
     * automotiva ceara", "automotiva" na região da posição…
     */
    private static List<String[]> variacoes(String termo) {
        List<String[]> lista = new ArrayList<>();
        Set<String> jaTem = new HashSet<>();
        jaTem.add(semAcento(termo).trim());
        List<String> termos = termosPrincipais(termo);
        if (termos.isEmpty()) return lista;
        String juntos = String.join(" ", termos);
        adicionarVariacao(lista, jaTem, juntos, "");
        // sinônimos de lugar industrial/comercial comum
        String[][] sinonimos = {
            {"planta", "fabrica"}, {"fabrica", "planta"},
            {"planta", "industria"}, {"fabrica", "industria"},
            {"industria", "fabrica"}, {"automotiva", "automoveis"},
            {"automotivo", "automoveis"}, {"polo", "distrito industrial"},
        };
        for (String[] par : sinonimos) {
            if (termos.contains(par[0])) {
                List<String> trocados = new ArrayList<>(termos);
                trocados.set(trocados.indexOf(par[0]), par[1]);
                adicionarVariacao(lista, jaTem, String.join(" ", trocados), "");
            }
        }
        // pares de termos principais (o nome pode estar mais curto no mapa)
        if (termos.size() >= 3) {
            adicionarVariacao(lista, jaTem,
                termos.get(0) + " " + termos.get(termos.size() - 1), "");
            adicionarVariacao(lista, jaTem,
                termos.get(1) + " " + termos.get(termos.size() - 1), "");
        }
        // termo mais distintivo na região da posição atual
        String distintivo = termos.get(0);
        for (String t : termos) if (t.length() > distintivo.length()) distintivo = t;
        adicionarVariacao(lista, jaTem, distintivo, "regiao");
        adicionarVariacao(lista, jaTem, juntos, "regiao");
        return lista.size() > 7 ? lista.subList(0, 7) : lista;
    }

    private static void adicionarVariacao(List<String[]> lista, Set<String> jaTem,
                                          String consulta, String modo) {
        String chave = consulta + "|" + modo;
        if (!consulta.trim().isEmpty() && jaTem.add(chave)) {
            lista.add(new String[]{consulta, modo});
        }
    }

    // palavra genérica de lugar pesa menos que o nome distintivo
    // ("Troller" identifica; "fábrica" qualquer uma tem)
    private static final Set<String> GENERICAS_BUSCA = new HashSet<>(
        java.util.Arrays.asList("fabrica", "planta", "industria", "shopping",
            "hospital", "mercado", "escola", "igreja", "posto", "restaurante",
            "hotel", "parque", "praia", "aeroporto", "rodoviaria",
            "universidade", "centro", "cidade", "rua", "avenida"));

    /** Quanto o resultado tem a ver com o termo (nome pesa mais). */
    private static int pontuar(String termo, Lugar lugar) {
        List<String> termos = termosPrincipais(termo);
        if (termos.isEmpty()) return 4 + lugar.pontosBase;
        String nome = semAcento(lugar.nome);
        String detalhe = semAcento(lugar.detalhe);
        Set<String> palavrasNome = new HashSet<>(
            java.util.Arrays.asList(nome.split("[^a-z0-9]+")));
        int pontos = lugar.pontosBase;
        for (String t : termos) {
            boolean generica = GENERICAS_BUSCA.contains(t);
            // sigla/nome inteiro como palavra ("PACE" no nome) pesa mais
            // que pedaço de outra palavra; começo de palavra (digitando)
            // também conta, sem exigir a palavra completa
            if (palavrasNome.contains(t)) pontos += generica ? 4 : 8;
            else if (nome.contains(t)) pontos += generica ? 3 : 6;
            else if (comecaPalavra(nome, t)) pontos += generica ? 2 : 4;
            else if (detalhe.contains(t)) pontos += generica ? 1 : 2;
        }
        if (nome.contains(String.join(" ", termos))) pontos += 4;
        return pontos;
    }

    /** Alguma palavra do texto começa com o termo (busca enquanto digita). */
    private static boolean comecaPalavra(String texto, String termo) {
        if (termo.length() < 4) return false;
        for (String palavra : texto.split("[^a-z0-9]+")) {
            if (palavra.startsWith(termo)) return true;
        }
        return false;
    }

    /**
     * Bom = todos os termos principais aparecem no nome ou no endereço.
     * "Shopping Iguatemi Bosque" sem "bosque" em lugar nenhum não é bom:
     * dispara as variações em vez de entregar o lugar errado confiante.
     */
    private static boolean temResultadoBom(String termo, List<Lugar> lugares) {
        List<String> termos = termosPrincipais(termo);
        if (termos.isEmpty()) return !lugares.isEmpty();
        for (Lugar lugar : lugares) {
            if (lugar.pontosBase > 0) return true; // base local conhecida
            String tudo = semAcento(lugar.nome) + " " + semAcento(lugar.detalhe);
            boolean todos = true;
            for (String t : termos) {
                // ordem das palavras não importa; começo de palavra vale
                if (!tudo.contains(t) && !comecaPalavra(tudo, t)) {
                    todos = false;
                    break;
                }
            }
            if (todos) return true;
        }
        return false;
    }

    /** Melhor relação com o termo primeiro; perto da posição desempata. */
    private static void ordenarResultados(String termo, List<Lugar> lugares,
                                          double gpsLat, double gpsLon) {
        lugares.sort((a, b) -> {
            int pa = pontuar(termo, a), pb = pontuar(termo, b);
            if (pa != pb) return Integer.compare(pb, pa);
            if (a.aproximado != b.aproximado) return a.aproximado ? 1 : -1;
            if (!Double.isNaN(gpsLat)) {
                double da = Plano.haversineKm(gpsLat, gpsLon, a.lat, a.lon);
                double db = Plano.haversineKm(gpsLat, gpsLon, b.lat, b.lon);
                if (Math.abs(da - db) > 5) return Double.compare(da, db);
            }
            return 0;
        });
    }

    /**
     * Lê "Rua X, 123, Bairro, Cidade, UF" e devolve {ruaEstruturada,
     * cidade, estado} para a busca estruturada do Nominatim
     * (street = "<número> <rua>"). Null se não parecer endereço.
     */
    private static String[] interpretarEndereco(String termo) {
        String[] partes = termo.split(",");
        if (partes.length < 2) return null;
        String primeira = partes[0].trim();
        String numero = "";
        String rua = primeira;
        // "Rua X 123" ou "123 Rua X" na primeira parte
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("^(.*?)[\\s,]+(\\d+[A-Za-z]?)$").matcher(primeira);
        if (m.matches() && m.group(1).trim().length() >= 3) {
            rua = m.group(1).trim();
            numero = m.group(2);
        } else if (partes.length >= 3 && partes[1].trim().matches("\\d+[A-Za-z]?")) {
            numero = partes[1].trim();
        }
        String ruaBaixa = rua.toLowerCase(Locale.ROOT);
        boolean pareceRua = ruaBaixa.startsWith("rua ") || ruaBaixa.startsWith("avenida ")
            || ruaBaixa.startsWith("av ") || ruaBaixa.startsWith("av. ")
            || ruaBaixa.startsWith("travessa ") || ruaBaixa.startsWith("alameda ")
            || ruaBaixa.startsWith("rodovia ") || ruaBaixa.startsWith("estrada ")
            || ruaBaixa.startsWith("praça ") || ruaBaixa.startsWith("praca ")
            || !numero.isEmpty();
        if (!pareceRua) return null;
        String street = numero.isEmpty() ? rua : numero + " " + rua;
        // cidade: penúltima parte útil (ou última, se não houver UF);
        // UF de 2 letras no fim vira estado
        String cidade = "", estado = "";
        String ultima = partes[partes.length - 1].trim();
        if (ultima.matches("[A-Za-z]{2}") && partes.length >= 3) {
            estado = ultima.toUpperCase(Locale.ROOT);
            cidade = partes[partes.length - 2].trim();
        } else if (partes.length >= 3 || !numero.isEmpty()) {
            cidade = ultima;
        }
        if (cidade.matches("\\d+[A-Za-z]?")) cidade = "";
        return new String[]{street, cidade, estado};
    }

    private static void adicionarResultados(List<Lugar> lugares, Set<String> vistos,
                                            JSONArray arr) throws Exception {
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            JSONObject end = o.optJSONObject("address");
            String nome = nomeCurto(o, end);
            String endereco = enderecoCompleto(o, end, nome);
            Lugar lugar = new Lugar(nome, endereco,
                o.optString("type", ""), o.getDouble("lat"), o.getDouble("lon"));
            String chavePerto = semAcento(nome) + "@"
                + String.format(Locale.US, "%.3f,%.3f", lugar.lat, lugar.lon);
            if (vistos.add(lugar.chave()) && vistos.add(chavePerto)) {
                lugares.add(lugar);
            }
        }
    }

    /** Nome curto: lugar, ou "Rua, número", ou cidade. */
    private static String nomeCurto(JSONObject o, JSONObject end) {
        String nome = o.optString("name", "");
        if (end != null) {
            String rua = end.optString("road", "");
            String numero = end.optString("house_number", "");
            if (nome.isEmpty() && !rua.isEmpty()) {
                return numero.isEmpty() ? rua : rua + ", " + numero;
            }
            if (!nome.isEmpty() && !rua.isEmpty() && !nome.equals(rua)
                    && !numero.isEmpty()) {
                return nome; // lugar conhecido; endereço vai no detalhe
            }
        }
        if (!nome.isEmpty()) return nome;
        String completo = o.optString("display_name", "");
        return completo.split(",")[0].trim();
    }

    /** Endereço completo: rua, número · bairro · cidade/UF · CEP. */
    private static String enderecoCompleto(JSONObject o, JSONObject end, String nome) {
        if (end == null) return o.optString("display_name", nome);
        List<String> pedacos = new ArrayList<>();
        String rua = end.optString("road", "");
        String numero = end.optString("house_number", "");
        if (!rua.isEmpty()) pedacos.add(numero.isEmpty() ? rua : rua + ", " + numero);
        String bairro = primeira(end, "suburb", "neighbourhood", "city_district");
        if (!bairro.isEmpty() && !bairro.equals(nome)) pedacos.add(bairro);
        String cidade = primeira(end, "city", "town", "municipality", "village");
        String uf = ufDe(end);
        if (!cidade.isEmpty()) pedacos.add(uf.isEmpty() ? cidade : cidade + "/" + uf);
        else if (!uf.isEmpty()) pedacos.add(uf);
        String cep = end.optString("postcode", "");
        if (!cep.isEmpty()) pedacos.add("CEP " + cep);
        if (pedacos.isEmpty()) return o.optString("display_name", nome);
        return String.join(" \u00b7 ", pedacos);
    }

    // ================= rotas alternativas (v0.9) =================

    /** Preferências de rota da pessoa (configurações estilo Waze). */
    static class Preferencias {
        boolean evitarTerra = true;
        boolean evitarPedagio = false;
        boolean evitarBalsa = false;
        boolean preferirViaPrincipal = true;
        String tomtomKey = ""; // chave gratuita configurável (opcional)
    }

    /** Aviso passageiro da fonte de mapas (quem chama mostra em toast). */
    static String ultimoAvisoFonte = "";

    private static class Candidata {
        Plano.RotaAtual rota;
        List<double[]> brutos;
        String fonte = "";
    }

    static Plano.RotaAtual calcularRota(String origemNome, double oLat, double oLon,
                                        String destinoNome, double dLat, double dLon)
            throws Erro {
        return calcularRota(origemNome, "", oLat, oLon, destinoNome, "", dLat, dLon,
            new Preferencias());
    }

    static Plano.RotaAtual calcularRota(String origemNome, String origemEndereco,
                                        double oLat, double oLon,
                                        String destinoNome, String destinoEndereco,
                                        double dLat, double dLon,
                                        Preferencias pref) throws Erro {
        Plano.RotaAtual r = calcularRotas(origemNome, origemEndereco, oLat, oLon,
            destinoNome, destinoEndereco, dLat, dLon, pref).get(0);
        finalizarRota(r);
        return r;
    }

    /**
     * Rotas alternativas validadas, recomendada primeiro. Quem chama
     * mostra as opções (tempo, distância, via e avisos) e, ao escolher,
     * chama finalizarRota para montar as paradas em viagem longa.
     */
    static List<Plano.RotaAtual> calcularRotas(
            String origemNome, String origemEndereco, double oLat, double oLon,
            String destinoNome, String destinoEndereco, double dLat, double dLon,
            Preferencias pref) throws Erro {
        if (pref == null) pref = new Preferencias();
        List<Candidata> candidatas = new ArrayList<>();
        Erro ultimoErro = null;
        ultimoAvisoFonte = "";
        if (pref.tomtomKey != null && !pref.tomtomKey.trim().isEmpty()) {
            try {
                candidatas.addAll(candidatasTomTom(origemNome, origemEndereco,
                    oLat, oLon, destinoNome, destinoEndereco, dLat, dLon, pref));
            } catch (Exception e) {
                ultimoAvisoFonte = "TomTom não respondeu; usando mapa aberto.";
            }
        }
        try {
            candidatas.addAll(candidatasOsrm(origemNome, origemEndereco, oLat, oLon,
                destinoNome, destinoEndereco, dLat, dLon));
        } catch (Erro e) {
            ultimoErro = e;
        }
        try {
            candidatas.addAll(candidatasValhalla(origemNome, origemEndereco,
                oLat, oLon, destinoNome, destinoEndereco, dLat, dLon, pref));
        } catch (Erro e) {
            if (ultimoErro == null) ultimoErro = e;
        }
        candidatas.removeIf(c -> c.brutos == null || c.brutos.size() < 2);
        if (candidatas.isEmpty()) {
            throw ultimoErro != null ? ultimoErro : new Erro(
                "Não achei caminho de carro entre esses dois lugares. "
                    + "Confira a origem e o destino e tente de novo.");
        }
        // Valida TODAS antes de deduplicar/cortar: cortar antes podia
        // descartar justamente a alternativa pavimentada (v0.12).
        if (candidatas.size() > 10) candidatas = candidatas.subList(0, 10);
        for (Candidata c : candidatas) validarSuperficie(c);
        final Preferencias p = pref;
        candidatas = deduplicar(candidatas, p);
        candidatas.sort((a, b) -> {
            int classe = Integer.compare(classeRota(a.rota, p), classeRota(b.rota, p));
            return classe != 0 ? classe
                : Double.compare(notaRota(a.rota, p), notaRota(b.rota, p));
        });
        if (candidatas.size() > 4) candidatas = candidatas.subList(0, 4);
        List<Plano.RotaAtual> rotas = new ArrayList<>();
        for (Candidata c : candidatas) {
            montarAviso(c.rota);
            c.rota.paradas = Plano.gerarParadas(c.rota);
            rotas.add(c.rota);
        }
        return rotas;
    }

    /** Monta as paradas reais (viagem longa) da rota escolhida. */
    static void finalizarRota(Plano.RotaAtual r) {
        if (!r.longa()) {
            r.paradas = new ArrayList<>();
            r.paradas.add(new Plano.Ponto(r.origemNome + " (saída)", 0,
                "🏁 saída", false, r.origemLat, r.origemLon));
            r.paradas.add(new Plano.Ponto(r.destinoNome + " (chegada)",
                r.distanciaKm, "🏁 destino", false, r.destinoLat, r.destinoLon));
            return;
        }
        try {
            r.paradas = buscarParadasReais(r);
            boolean algumaReal = false;
            for (Plano.Ponto ponto : r.paradas) {
                if (ponto.exibivel()) { algumaReal = true; break; }
            }
            if (!algumaReal) r.paradas = Plano.gerarParadas(r);
        } catch (Exception e) {
            r.paradas = Plano.gerarParadas(r);
        }
    }

    /**
     * Nota em "minutos equivalentes": tempo manda, mas terra/areia com
     * "evitar" ligado pesa tanto que atalho de areia nunca ganha da
     * alternativa pavimentada, mesmo ela sendo mais longa.
     */
    /** Classe anti-areia: 0 pavimentada verificada, 1 não verificada,
     *  2 com terra/areia. Ordenação lexicográfica (v0.12): penalidade
     *  finita deixava atalho curto de areia vencer pavimentada longa. */
    private static int classeRota(Plano.RotaAtual r, Preferencias pref) {
        if (!pref.evitarTerra) return 0;
        if (r.terraKm > 0.05) return 2;
        return r.superficieVerificada ? 0 : 1;
    }

    private static double notaRota(Plano.RotaAtual r, Preferencias pref) {
        double nota = r.duracaoHoras * 60 + r.distanciaKm * 0.15;
        if (r.terraKm > 0.05) nota += r.terraKm * (pref.evitarTerra ? 10 : 5);
        if (r.pedagio && pref.evitarPedagio) nota += 45;
        if (r.balsa && pref.evitarBalsa) nota += 60;
        if (pref.preferirViaPrincipal && r.distanciaKm > 0) {
            nota -= 10 * Math.min(1, r.viaPrincipalKm / r.distanciaKm);
        }
        return nota;
    }

    private static void montarAviso(Plano.RotaAtual r) {
        List<String> avisos = new ArrayList<>();
        // rua fora do mapa aberto: a rota encaixa na via mais próxima,
        // sem inventar rua — e a pessoa fica sabendo antes de sair
        if (r.encaixeOrigemM > 50) {
            avisos.add("📍 sua rua não consta no mapa; a rota começa na via "
                + "mais próxima, a " + Plano.formatarDistancia(r.encaixeOrigemM / 1000));
        }
        if (r.encaixeDestinoM > 50) {
            avisos.add("📍 destino fora do mapa; a rota termina a "
                + Plano.formatarDistancia(r.encaixeDestinoM / 1000)
                + " da via mais próxima");
        }
        if (r.terraKm >= 0.2) {
            avisos.add("⚠️ " + Plano.formatarDistancia(r.terraKm)
                + " de estrada de terra/areia");
        } else if (r.terraKm > 0.05) {
            avisos.add("⚠️ trecho curto de terra/areia ("
                + Plano.formatarDistancia(r.terraKm) + ")");
        }
        if (r.terraKm <= 0.05 && !r.superficieVerificada) {
            avisos.add("⚠️ superfície não verificada no mapa");
        }
        if (r.pedagio) avisos.add("💰 tem pedágio");
        if (r.balsa) avisos.add("⛴️ tem balsa");
        r.avisoRota = String.join(" · ", avisos);
    }

    /** Rótulo curto dos avisos para o cartão de alternativa. */
    static String avisosCurtos(Plano.RotaAtual r) {
        List<String> avisos = new ArrayList<>();
        if (r.terraKm >= 0.05) {
            avisos.add("⚠️ terra/areia " + Plano.formatarDistancia(r.terraKm));
        } else if (r.superficieVerificada) {
            avisos.add("✅ sem terra/areia");
        } else {
            avisos.add("⚠️ superfície não verificada");
        }
        if (r.pedagio) avisos.add("💰 pedágio");
        if (r.balsa) avisos.add("⛴️ balsa");
        return String.join(" · ", avisos);
    }

    private static Plano.RotaAtual baseRota(String origemNome, String origemEndereco,
                                            double oLat, double oLon,
                                            String destinoNome, String destinoEndereco,
                                            double dLat, double dLon) {
        Plano.RotaAtual r = new Plano.RotaAtual();
        r.origemNome = origemNome;
        r.destinoNome = destinoNome;
        r.origemEndereco = origemEndereco == null ? "" : origemEndereco;
        r.destinoEndereco = destinoEndereco == null ? "" : destinoEndereco;
        r.origemLat = oLat; r.origemLon = oLon;
        r.destinoLat = dLat; r.destinoLon = dLon;
        return r;
    }

    private static void fecharGeometria(Candidata c, List<double[]> brutos) {
        double tolerancia = c.rota.distanciaKm < 5 ? 0.00005
            : c.rota.distanciaKm < 30 ? 0.00015 : 0.00045;
        c.brutos = brutos;
        c.rota.pontos = simplificar(brutos, tolerancia).toArray(new double[0][]);
    }

    private static String resumoVias(Map<String, Double> kmPorVia) {
        List<Map.Entry<String, Double>> vias = new ArrayList<>(kmPorVia.entrySet());
        vias.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
        List<String> nomes = new ArrayList<>();
        for (Map.Entry<String, Double> via : vias) {
            if (via.getValue() < 0.4 || nomes.size() >= 2) continue;
            if (!nomes.contains(via.getKey())) nomes.add(via.getKey());
        }
        return String.join(" · ", nomes);
    }

    // ---- candidatas OSRM ----
    private static List<Candidata> candidatasOsrm(
            String origemNome, String origemEndereco, double oLat, double oLon,
            String destinoNome, String destinoEndereco, double dLat, double dLon)
            throws Erro {
        try {
            String url = String.format(Locale.US,
                "https://router.project-osrm.org/route/v1/driving/"
                    + "%f,%f;%f,%f?overview=full&geometries=geojson&steps=true"
                    + "&alternatives=3",
                oLon, oLat, dLon, dLat);
            JSONObject j = new JSONObject(get(url));
            if (!"Ok".equals(j.optString("code")) || j.optJSONArray("routes") == null
                    || j.getJSONArray("routes").length() == 0) {
                throw new Erro("Não achei caminho de carro entre esses dois lugares.");
            }
            List<Candidata> lista = new ArrayList<>();
            JSONArray rotas = j.getJSONArray("routes");
            JSONArray waypoints = j.optJSONArray("waypoints");
            double encaixeOrigem = waypoints != null && waypoints.length() > 0
                ? waypoints.getJSONObject(0).optDouble("distance", 0) : 0;
            double encaixeDestino = waypoints != null && waypoints.length() > 1
                ? waypoints.getJSONObject(1).optDouble("distance", 0) : 0;
            for (int i = 0; i < rotas.length(); i++) {
                JSONObject rota = rotas.getJSONObject(i);
                JSONArray coords = rota.getJSONObject("geometry")
                    .getJSONArray("coordinates");
                List<double[]> brutos = new ArrayList<>();
                for (int k = 0; k < coords.length(); k++) {
                    JSONArray par = coords.getJSONArray(k);
                    brutos.add(new double[]{par.getDouble(1), par.getDouble(0)});
                }
                if (brutos.size() < 2) continue;
                Candidata c = new Candidata();
                c.fonte = "OSRM";
                c.rota = baseRota(origemNome, origemEndereco, oLat, oLon,
                    destinoNome, destinoEndereco, dLat, dLon);
                c.rota.distanciaKm = rota.getDouble("distance") / 1000.0;
                c.rota.duracaoHoras = rota.getDouble("duration") / 3600.0;
                c.rota.encaixeOrigemM = encaixeOrigem;
                c.rota.encaixeDestinoM = encaixeDestino;
                fecharGeometria(c, brutos);
                c.rota.manobras = lerManobras(rota, destinoNome);
                Map<String, Double> kmPorVia = new HashMap<>();
                JSONArray legs = rota.optJSONArray("legs");
                if (legs != null) for (int l = 0; l < legs.length(); l++) {
                    JSONArray steps = legs.getJSONObject(l).optJSONArray("steps");
                    if (steps == null) continue;
                    for (int k = 0; k < steps.length(); k++) {
                        JSONObject step = steps.getJSONObject(k);
                        String via = step.optString("ref", "");
                        if (via.isEmpty()) via = step.optString("name", "");
                        via = via.split(";")[0].trim();
                        if (!via.isEmpty()) {
                            kmPorVia.merge(via, step.optDouble("distance") / 1000.0,
                                Double::sum);
                        }
                        if ("ferry".equals(step.optString("mode", ""))) {
                            c.rota.balsa = true;
                        }
                    }
                }
                c.rota.viaResumo = resumoVias(kmPorVia);
                lista.add(c);
            }
            return lista;
        } catch (Erro e) {
            throw e;
        } catch (Exception e) {
            throw new Erro("Não consegui calcular a rota agora. "
                + "A rota guardada continua valendo; tente de novo com internet.");
        }
    }

    // ---- candidatas TomTom (fonte principal com chave gratuita) ----
    private static List<Candidata> candidatasTomTom(
            String origemNome, String origemEndereco, double oLat, double oLon,
            String destinoNome, String destinoEndereco, double dLat, double dLon,
            Preferencias pref) throws Exception {
        List<String> evitar = new ArrayList<>();
        if (pref.evitarTerra) evitar.add("unpavedRoads");
        if (pref.evitarPedagio) evitar.add("tollRoads");
        if (pref.evitarBalsa) evitar.add("ferries");
        StringBuilder url = new StringBuilder(String.format(Locale.US,
            "https://api.tomtom.com/routing/1/calculateRoute/%f,%f:%f,%f/json",
            oLat, oLon, dLat, dLon));
        url.append("?key=").append(URLEncoder.encode(pref.tomtomKey.trim(), "UTF-8"));
        url.append("&routeType=").append(pref.preferirViaPrincipal ? "fastest" : "shortest");
        url.append("&traffic=false&travelMode=car&instructionsType=text");
        url.append("&language=pt-BR&maxAlternatives=2");
        if (!evitar.isEmpty()) {
            url.append("&avoid=").append(String.join(",", evitar));
        }
        JSONObject j = new JSONObject(get(url.toString()));
        JSONArray rotas = j.optJSONArray("routes");
        List<Candidata> lista = new ArrayList<>();
        if (rotas == null) return lista;
        for (int i = 0; i < rotas.length(); i++) {
            JSONObject rota = rotas.getJSONObject(i);
            JSONObject resumo = rota.getJSONObject("summary");
            JSONArray legs = rota.getJSONArray("legs");
            List<double[]> brutos = new ArrayList<>();
            Map<String, Double> kmPorVia = new HashMap<>();
            for (int l = 0; l < legs.length(); l++) {
                JSONArray pontos = legs.getJSONObject(l).optJSONArray("points");
                if (pontos == null) continue;
                for (int k = 0; k < pontos.length(); k++) {
                    JSONObject pt = pontos.getJSONObject(k);
                    brutos.add(new double[]{pt.getDouble("latitude"),
                        pt.getDouble("longitude")});
                }
            }
            if (brutos.size() < 2) continue;
            Candidata c = new Candidata();
            c.fonte = "TomTom";
            c.rota = baseRota(origemNome, origemEndereco, oLat, oLon,
                destinoNome, destinoEndereco, dLat, dLon);
            c.rota.distanciaKm = resumo.getDouble("lengthInMeters") / 1000.0;
            c.rota.duracaoHoras = resumo.getDouble("travelTimeInSeconds") / 3600.0;
            fecharGeometria(c, brutos);
            // instruções e seções (pedágio/balsa/terra quando constarem)
            JSONObject guidance = rota.optJSONObject("guidance");
            JSONArray instrucoes = guidance == null ? null
                : guidance.optJSONArray("instructions");
            if (instrucoes != null) {
                for (int k = 0; k < instrucoes.length(); k++) {
                    JSONObject ins = instrucoes.getJSONObject(k);
                    String texto = ins.optString("message", "");
                    if (texto.isEmpty()) continue;
                    double km = ins.optDouble("routeOffsetInMeters", 0) / 1000.0;
                    String manobra = ins.optString("maneuver", "");
                    c.rota.manobras.add(new Plano.Manobra(km,
                        setaTomTom(manobra), texto,
                        manobra.contains("ARRIVE")));
                    String rua = ins.optString("street", "");
                    if (!rua.isEmpty()) kmPorVia.merge(rua, 0.5, Double::sum);
                }
            }
            JSONArray secoes = rota.optJSONArray("sections");
            if (secoes != null) {
                for (int k = 0; k < secoes.length(); k++) {
                    String tipo = secoes.getJSONObject(k)
                        .optString("sectionType", "").toUpperCase(Locale.US);
                    if (tipo.contains("TOLL")) c.rota.pedagio = true;
                    if (tipo.contains("FERRY")) c.rota.balsa = true;
                }
            }
            c.rota.viaResumo = resumoVias(kmPorVia);
            lista.add(c);
        }
        return lista;
    }

    private static String setaTomTom(String manobra) {
        if (manobra.contains("ARRIVE")) return "🏁";
        if (manobra.contains("UTURN")) return "↩";
        if (manobra.contains("LEFT")) return "⬅";
        if (manobra.contains("RIGHT")) return "➡";
        return "⬆";
    }

    // ---- candidatas Valhalla (custo de carro pelas configurações) ----
    private static List<Candidata> candidatasValhalla(
            String origemNome, String origemEndereco, double oLat, double oLon,
            String destinoNome, String destinoEndereco, double dLat, double dLon,
            Preferencias pref) throws Erro {
        try {
            JSONObject opcoes = new JSONObject();
            opcoes.put("use_highways", pref.preferirViaPrincipal ? 1.0 : 0.5);
            opcoes.put("use_tolls", pref.evitarPedagio ? 0.0 : 0.5);
            opcoes.put("use_ferry", pref.evitarBalsa ? 0.0 : 0.5);
            opcoes.put("use_tracks", pref.evitarTerra ? 0.0 : 0.5);
            opcoes.put("exclude_unpaved", pref.evitarTerra);
            JSONObject corpo = new JSONObject();
            JSONArray locais = new JSONArray();
            locais.put(new JSONObject().put("lat", oLat).put("lon", oLon));
            locais.put(new JSONObject().put("lat", dLat).put("lon", dLon));
            corpo.put("locations", locais);
            corpo.put("costing", "auto");
            corpo.put("units", "kilometers");
            corpo.put("language", "pt-BR");
            corpo.put("alternates", 2);
            corpo.put("costing_options",
                new JSONObject().put("auto", opcoes));
            JSONObject j = new JSONObject(postJson(
                "https://valhalla1.openstreetmap.de/route", corpo, 30000));
            List<JSONObject> viagens = new ArrayList<>();
            if (j.optJSONObject("trip") != null) viagens.add(j.getJSONObject("trip"));
            JSONArray alt = j.optJSONArray("alternates");
            if (alt != null) for (int i = 0; i < alt.length(); i++) {
                JSONObject viagem = alt.getJSONObject(i).optJSONObject("trip");
                if (viagem != null) viagens.add(viagem);
            }
            List<Candidata> lista = new ArrayList<>();
            for (JSONObject viagem : viagens) {
                JSONObject resumo = viagem.getJSONObject("summary");
                JSONArray legs = viagem.getJSONArray("legs");
                List<double[]> brutos = new ArrayList<>();
                List<Plano.Manobra> manobras = new ArrayList<>();
                Map<String, Double> kmPorVia = new HashMap<>();
                double km = 0;
                for (int l = 0; l < legs.length(); l++) {
                    JSONObject leg = legs.getJSONObject(l);
                    brutos.addAll(decodificarPolyline6(leg.optString("shape", "")));
                    JSONArray ms = leg.optJSONArray("maneuvers");
                    if (ms == null) continue;
                    for (int k = 0; k < ms.length(); k++) {
                        JSONObject m = ms.getJSONObject(k);
                        double comprimento = m.optDouble("length", 0);
                        JSONArray ruas = m.optJSONArray("street_names");
                        if (ruas != null && ruas.length() > 0) {
                            kmPorVia.merge(ruas.optString(0), comprimento, Double::sum);
                        }
                        String instrucao = m.optString("instruction", "");
                        int tipo = m.optInt("type", 0);
                        if (!instrucao.isEmpty()) {
                            manobras.add(new Plano.Manobra(km, setaValhalla(tipo),
                                instrucao, tipo >= 4 && tipo <= 6));
                        }
                        km += comprimento;
                    }
                }
                if (brutos.size() < 2) continue;
                Candidata c = new Candidata();
                c.fonte = "Valhalla";
                c.rota = baseRota(origemNome, origemEndereco, oLat, oLon,
                    destinoNome, destinoEndereco, dLat, dLon);
                c.rota.distanciaKm = resumo.getDouble("length");
                c.rota.duracaoHoras = resumo.getDouble("time") / 3600.0;
                c.rota.pedagio = resumo.optBoolean("has_toll", false);
                c.rota.balsa = resumo.optBoolean("has_ferry", false);
                fecharGeometria(c, brutos);
                c.rota.manobras = manobras;
                c.rota.viaResumo = resumoVias(kmPorVia);
                lista.add(c);
            }
            if (lista.isEmpty()) throw new Erro("Sem rota no Valhalla.");
            return lista;
        } catch (Erro e) {
            throw e;
        } catch (Exception e) {
            throw new Erro("Não consegui calcular a rota agora. "
                + "A rota guardada continua valendo; tente de novo com internet.");
        }
    }

    private static String setaValhalla(int tipo) {
        switch (tipo) {
            case 4: case 5: case 6: return "🏁";
            case 10: case 11: case 20: return "➡";
            case 14: case 15: case 21: return "⬅";
            case 9: case 18: case 23: return "↱";
            case 16: case 19: case 24: return "↰";
            case 12: case 13: return "↩";
            default: return "⬆";
        }
    }

    /** Polyline precisão 6 (formato do Valhalla). */
    private static List<double[]> decodificarPolyline6(String codificada) {
        List<double[]> pontos = new ArrayList<>();
        int indice = 0, lat = 0, lon = 0;
        while (indice < codificada.length()) {
            int[] deltaLat = lerDelta(codificada, indice);
            indice = deltaLat[1];
            int[] deltaLon = lerDelta(codificada, indice);
            indice = deltaLon[1];
            lat += deltaLat[0];
            lon += deltaLon[0];
            pontos.add(new double[]{lat / 1e6, lon / 1e6});
        }
        return pontos;
    }

    private static int[] lerDelta(String s, int indice) {
        int resultado = 0, deslocamento = 0, b;
        do {
            b = s.charAt(indice++) - 63;
            resultado |= (b & 0x1f) << deslocamento;
            deslocamento += 5;
        } while (b >= 0x20);
        int delta = (resultado & 1) != 0 ? ~(resultado >> 1) : resultado >> 1;
        return new int[]{delta, indice};
    }

    private static String codificarPolyline6(List<double[]> pontos) {
        StringBuilder sb = new StringBuilder();
        int latAnterior = 0, lonAnterior = 0;
        for (double[] ponto : pontos) {
            int lat = (int) Math.round(ponto[0] * 1e6);
            int lon = (int) Math.round(ponto[1] * 1e6);
            sb.append(codificarDelta(lat - latAnterior));
            sb.append(codificarDelta(lon - lonAnterior));
            latAnterior = lat;
            lonAnterior = lon;
        }
        return sb.toString();
    }

    private static String codificarDelta(int valor) {
        int v = valor < 0 ? ~(valor << 1) : valor << 1;
        StringBuilder sb = new StringBuilder();
        while (v >= 0x20) {
            sb.append((char) ((0x20 | (v & 0x1f)) + 63));
            v >>= 5;
        }
        sb.append((char) (v + 63));
        return sb.toString();
    }

    /** Mesma rota vinda dos dois motores vira uma opção só. */
    private static List<Candidata> deduplicar(List<Candidata> candidatas,
                                              Preferencias pref) {
        List<Candidata> unicas = new ArrayList<>();
        for (Candidata c : candidatas) {
            if (c.brutos == null || c.brutos.isEmpty()) continue;
            int duplicada = -1;
            for (int i = 0; i < unicas.size(); i++) {
                Candidata u = unicas.get(i);
                double diff = Math.abs(c.rota.distanciaKm - u.rota.distanciaKm);
                if (diff > Math.max(0.3, u.rota.distanciaKm * 0.04)) continue;
                double[] meioC = c.brutos.get(c.brutos.size() / 2);
                double[] meioU = u.brutos.get(u.brutos.size() / 2);
                if (Plano.haversineKm(meioC[0], meioC[1], meioU[0], meioU[1]) < 0.4) {
                    duplicada = i;
                    break;
                }
            }
            if (duplicada < 0) {
                unicas.add(c);
            } else {
                // mesma rota de motores diferentes: fica a mais segura
                Candidata u = unicas.get(duplicada);
                int cc = classeRota(c.rota, pref), cu = classeRota(u.rota, pref);
                if (cc < cu || (cc == cu && notaRota(c.rota, pref) < notaRota(u.rota, pref))) {
                    unicas.set(duplicada, c);
                }
            }
        }
        return unicas;
    }

    // ---- validação de superfície/pedágio/balsa nas vias do OSM ----
    private static void validarSuperficie(Candidata c) {
        if (validarTrace(c)) return;
        validarOverpass(c); // reserva; se falhar, fica "não verificado"
    }

    /**
     * trace_attributes do Valhalla: superfície, classe da via, pedágio e
     * uso de cada trecho da rota, direto dos dados do OpenStreetMap.
     */
    private static boolean validarTrace(Candidata c) {
        try {
            double terra = 0, principal = 0, total = 0, desconhecido = 0;
            boolean pedagio = c.rota.pedagio, balsa = c.rota.balsa;
            int trechos = 0;
            for (int ini = 0; ini < c.brutos.size() - 1; ini += 700) {
                int fim = Math.min(c.brutos.size(), ini + 701);
                List<double[]> pedaco = c.brutos.subList(ini, fim);
                JSONObject filtros = new JSONObject();
                filtros.put("attributes", new JSONArray()
                    .put("edge.surface").put("edge.use").put("edge.road_class")
                    .put("edge.toll").put("edge.length"));
                filtros.put("action", "include");
                JSONObject corpo = new JSONObject();
                corpo.put("encoded_polyline", codificarPolyline6(pedaco));
                corpo.put("costing", "auto");
                corpo.put("shape_match", "edge_walk");
                corpo.put("filters", filtros);
                JSONObject j = new JSONObject(postJson(
                    "https://valhalla1.openstreetmap.de/trace_attributes",
                    corpo, 30000));
                JSONArray edges = j.optJSONArray("edges");
                if (edges == null || edges.length() == 0) return false;
                trechos += edges.length();
                for (int i = 0; i < edges.length(); i++) {
                    JSONObject e = edges.getJSONObject(i);
                    double comprimento = e.optDouble("length", 0);
                    String superficie = e.optString("surface", "");
                    String uso = e.optString("use", "");
                    String classe = e.optString("road_class", "");
                    total += comprimento;
                    boolean terraTrecho = superficie.equals("gravel")
                        || superficie.equals("dirt") || superficie.equals("compacted")
                        || superficie.equals("path") || superficie.equals("impassable")
                        || superficie.equals("unpaved") || superficie.equals("sand")
                        || superficie.equals("ground") || superficie.equals("earth")
                        || superficie.equals("mud") || superficie.equals("grass")
                        || superficie.equals("fine_gravel")
                        || uso.equals("track") || uso.equals("path");
                    boolean pavimentado = superficie.equals("paved")
                        || superficie.equals("asphalt") || superficie.equals("concrete")
                        || superficie.equals("paving_stones")
                        || superficie.equals("sett") || superficie.equals("cobblestone")
                        || superficie.equals("metal") || superficie.equals("wood");
                    if (terraTrecho) terra += comprimento;
                    else if (!pavimentado) desconhecido += comprimento;
                    if (classe.equals("motorway") || classe.equals("trunk")
                            || classe.equals("primary")) {
                        principal += comprimento;
                    }
                    if (e.optBoolean("toll", false)) pedagio = true;
                    if (uso.equals("ferry")) balsa = true;
                }
            }
            if (trechos == 0) return false;
            c.rota.terraKm = terra;
            c.rota.viaPrincipalKm = principal;
            c.rota.pedagio = pedagio;
            c.rota.balsa = balsa;
            // sem registro de superfície em trecho relevante não é
            // "sem terra": é não verificado (v0.12, honesto)
            c.rota.superficieVerificada =
                desconhecido <= Math.max(0.2, total * 0.10);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Reserva Overpass: vias de terra/areia, pedágio e balsa na caixa da
     * rota, casadas com a polyline. Só rota curta/média (caixa grande
     * demais sobrecarrega o serviço público).
     */
    private static void validarOverpass(Candidata c) {
        try {
            double minLat = 90, maxLat = -90, minLon = 180, maxLon = -180;
            for (double[] pt : c.brutos) {
                minLat = Math.min(minLat, pt[0]); maxLat = Math.max(maxLat, pt[0]);
                minLon = Math.min(minLon, pt[1]); maxLon = Math.max(maxLon, pt[1]);
            }
            if (Plano.haversineKm(minLat, minLon, maxLat, maxLon) > 70) return;
            String bbox = String.format(Locale.US, "%f,%f,%f,%f",
                minLat - 0.002, minLon - 0.002, maxLat + 0.002, maxLon + 0.002);
            String q = "[out:json][timeout:20];("
                + "way[\"highway\"][\"surface\"~\"^(unpaved|sand|dirt|gravel|ground"
                + "|earth|mud|grass|compacted|fine_gravel)$\"](" + bbox + ");"
                + "way[\"highway\"~\"^(track|path|bridleway)$\"](" + bbox + ");"
                + "way[\"highway\"][\"tracktype\"~\"^(grade3|grade4|grade5)$\"]("
                + bbox + ");"
                + "way[\"toll\"=\"yes\"](" + bbox + ");"
                + "way[\"route\"=\"ferry\"](" + bbox + ");"
                + "node[\"barrier\"=\"toll_booth\"](" + bbox + ");"
                + ");out geom tags;";
            String corpo = "data=" + URLEncoder.encode(q, "UTF-8");
            String resposta;
            try {
                resposta = requisitar(
                    "https://overpass-api.de/api/interpreter", corpo, 20000);
            } catch (Exception principalFora) {
                resposta = requisitar(
                    "https://overpass.kumi.systems/api/interpreter", corpo, 20000);
            }
            JSONArray elementos = new JSONObject(resposta).optJSONArray("elements");
            if (elementos == null) return;
            // segmentos das vias problemáticas
            List<double[]> segmentos = new ArrayList<>(); // lat1,lon1,lat2,lon2,tipo
            List<double[]> pracas = new ArrayList<>();
            for (int i = 0; i < elementos.length(); i++) {
                JSONObject e = elementos.getJSONObject(i);
                JSONObject tags = e.optJSONObject("tags");
                if (tags == null) continue;
                if ("node".equals(e.optString("type"))) {
                    pracas.add(new double[]{e.optDouble("lat"), e.optDouble("lon")});
                    continue;
                }
                JSONArray geom = e.optJSONArray("geometry");
                if (geom == null) continue;
                double tipo = "ferry".equals(tags.optString("route", "")) ? 2
                    : "yes".equals(tags.optString("toll", "")) ? 1 : 0;
                for (int k = 1; k < geom.length(); k++) {
                    JSONObject a = geom.getJSONObject(k - 1);
                    JSONObject b = geom.getJSONObject(k);
                    segmentos.add(new double[]{a.getDouble("lat"), a.getDouble("lon"),
                        b.getDouble("lat"), b.getDouble("lon"), tipo});
                }
            }
            double terra = 0;
            boolean pedagio = c.rota.pedagio, balsa = c.rota.balsa;
            double[] acumulado = Plano.kmAcumulado(
                c.brutos.toArray(new double[0][]));
            for (int i = 1; i < c.brutos.size(); i++) {
                double comprimento = acumulado[i] - acumulado[i - 1];
                if (comprimento <= 0) continue;
                double[] a = c.brutos.get(i - 1), b = c.brutos.get(i);
                double meioLat = (a[0] + b[0]) / 2, meioLon = (a[1] + b[1]) / 2;
                double melhorDist = Double.MAX_VALUE;
                double melhorTipo = -1;
                for (double[] seg : segmentos) {
                    if (Math.abs(seg[0] - meioLat) > 0.002
                            && Math.abs(seg[2] - meioLat) > 0.002) continue;
                    if (Math.abs(seg[1] - meioLon) > 0.002
                            && Math.abs(seg[3] - meioLon) > 0.002) continue;
                    double dist = distanciaPontoSegmentoM(meioLat, meioLon,
                        seg[0], seg[1], seg[2], seg[3]);
                    if (dist < melhorDist) {
                        melhorDist = dist;
                        melhorTipo = seg[4];
                    }
                }
                if (melhorDist <= 25) {
                    if (melhorTipo == 0) terra += comprimento;
                    else if (melhorTipo == 1) pedagio = true;
                    else if (melhorTipo == 2) balsa = true;
                }
                for (double[] praca : pracas) {
                    if (Plano.haversineKm(meioLat, meioLon, praca[0], praca[1])
                            < 0.08) {
                        pedagio = true;
                    }
                }
            }
            c.rota.terraKm = terra;
            c.rota.pedagio = pedagio;
            c.rota.balsa = balsa;
            // Overpass só acha terra conhecida; ausência não prova asfalto
            c.rota.superficieVerificada = false;
        } catch (Exception ignorado) {
            // sem validação: aviso honesto de "não verificado"
        }
    }

    private static double distanciaPontoSegmentoM(double lat, double lon,
                                                  double aLat, double aLon,
                                                  double bLat, double bLon) {
        double cos = Math.cos(Math.toRadians(lat));
        double px = lon * 111320 * cos, py = lat * 110540;
        double ax = aLon * 111320 * cos, ay = aLat * 110540;
        double bx = bLon * 111320 * cos, by = bLat * 110540;
        double dx = bx - ax, dy = by - ay;
        double comp2 = dx * dx + dy * dy;
        double t = comp2 == 0 ? 0 : ((px - ax) * dx + (py - ay) * dy) / comp2;
        t = Math.max(0, Math.min(1, t));
        return Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
    }

    // ================= instruções reais (steps do OSRM) =================

    /** Lê os steps do OSRM e traduz cada manobra para pt-BR com rua. */
    private static List<Plano.Manobra> lerManobras(JSONObject rota, String destinoNome) {
        List<Plano.Manobra> lista = new ArrayList<>();
        try {
            JSONArray legs = rota.optJSONArray("legs");
            if (legs == null) return lista;
            double km = 0;
            for (int l = 0; l < legs.length(); l++) {
                JSONArray steps = legs.getJSONObject(l).optJSONArray("steps");
                if (steps == null) continue;
                for (int i = 0; i < steps.length(); i++) {
                    JSONObject step = steps.getJSONObject(i);
                    JSONObject man = step.optJSONObject("maneuver");
                    if (man == null) { km += step.optDouble("distance") / 1000.0; continue; }
                    String tipo = man.optString("type", "");
                    String mod = man.optString("modifier", "");
                    String rua = step.optString("name", "");
                    String ref = step.optString("ref", "");
                    if (rua.isEmpty()) rua = ref;
                    boolean chegada = "arrive".equals(tipo);
                    String texto = textoManobra(tipo, mod, rua, destinoNome,
                        man.optInt("exit", 0));
                    if (!texto.isEmpty()) {
                        lista.add(new Plano.Manobra(km, setaManobra(tipo, mod),
                            texto, chegada));
                    }
                    km += step.optDouble("distance") / 1000.0;
                }
            }
        } catch (Exception ignorado) {
            // sem steps, o mapa volta à instrução simplificada da linha
            return new ArrayList<>();
        }
        return lista;
    }

    private static String setaManobra(String tipo, String mod) {
        if ("arrive".equals(tipo)) return "🏁";
        if (mod.contains("uturn")) return "↩";
        if (mod.equals("sharp left") || mod.equals("left")) return "⬅";
        if (mod.equals("sharp right") || mod.equals("right")) return "➡";
        if (mod.contains("slight left")) return "↰";
        if (mod.contains("slight right")) return "↱";
        return "⬆";
    }

    private static String textoManobra(String tipo, String mod, String rua,
                                       String destinoNome, int saidaRotatoria) {
        String naRua = rua.isEmpty() ? "" : " na " + rua;
        String pelaRua = rua.isEmpty() ? "" : " pela " + rua;
        String paraRua = rua.isEmpty() ? "" : " para " + rua;
        switch (tipo) {
            case "depart":
                return rua.isEmpty() ? "Comece a viagem" : "Saia" + pelaRua;
            case "arrive":
                return "Você chegou: " + destinoNome;
            case "turn":
            case "end of road":
                if (mod.equals("left") || mod.equals("sharp left"))
                    return "Vire à esquerda" + naRua;
                if (mod.equals("right") || mod.equals("sharp right"))
                    return "Vire à direita" + naRua;
                if (mod.contains("slight left")) return "Mantenha à esquerda" + naRua;
                if (mod.contains("slight right")) return "Mantenha à direita" + naRua;
                if (mod.contains("uturn")) return "Faça o retorno" + naRua;
                return "Siga em frente" + pelaRua;
            case "new name":
            case "continue":
                return rua.isEmpty() ? "Continue em frente" : "Continue" + pelaRua;
            case "merge":
                return "Entre" + naRua;
            case "fork":
                return (mod.contains("left") ? "Na bifurcação, fique à esquerda"
                    : mod.contains("right") ? "Na bifurcação, fique à direita"
                    : "Na bifurcação, siga em frente") + paraRua;
            case "off ramp":
                return "Pegue a saída" + paraRua;
            case "on ramp":
                return "Pegue a entrada" + paraRua;
            case "roundabout":
            case "rotary":
            case "roundabout turn":
                return saidaRotatoria > 0
                    ? "Na rotatória, pegue a " + saidaRotatoria + "ª saída" + paraRua
                    : "Na rotatória, siga" + paraRua;
            case "exit roundabout":
            case "exit rotary":
                return "Saia da rotatória" + paraRua;
            default:
                return rua.isEmpty() ? "" : "Siga" + pelaRua;
        }
    }

    // ================= posto próximo (tanque baixo) =================

    /** Posto real perto da rota, para o aviso de tanque baixo. */
    static class Posto {
        final String nome, cidade;
        final double lat, lon, kmNaRota, desvioKm, distanciaKm;
        Posto(String n, String c, double la, double lo,
              double km, double desvio, double dist) {
            nome = n; cidade = c; lat = la; lon = lo;
            kmNaRota = km; desvioKm = desvio; distanciaKm = dist;
        }
    }

    /**
     * Posto de combustível mapeado mais útil: perto da linha da rota e,
     * se possível, ainda à frente de onde o carro está (kmAtual).
     * Null se não achar nada mapeado — quem chama diz isso honestamente.
     * Fora da thread principal.
     */
    static Posto postoProximo(Plano.RotaAtual rota, double kmAtual) {
        if (rota.vazia()) return null;
        double minLat = 90, maxLat = -90, minLon = 180, maxLon = -180;
        for (double[] pt : rota.pontos) {
            minLat = Math.min(minLat, pt[0]); maxLat = Math.max(maxLat, pt[0]);
            minLon = Math.min(minLon, pt[1]); maxLon = Math.max(maxLon, pt[1]);
        }
        double margem = 0.06; // ~6 km ao redor da rota
        String viewbox = String.format(Locale.US, "%f,%f,%f,%f",
            minLon - margem, maxLat + margem, maxLon + margem, minLat - margem);
        try {
            esperarNominatim();
            String url = "https://nominatim.openstreetmap.org/search"
                + "?format=jsonv2&limit=40&countrycodes=br&bounded=1"
                + "&addressdetails=1&accept-language=pt-BR&viewbox=" + viewbox
                + "&q=" + URLEncoder.encode("[fuel]", "UTF-8");
            JSONArray arr = new JSONArray(get(url));
            double[] acumulado = Plano.kmAcumulado(rota.pontos);
            Posto melhor = null;
            double melhorNota = Double.MAX_VALUE;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                double lat = o.getDouble("lat"), lon = o.getDouble("lon");
                double[] proj = Plano.projetarNaRota(rota.pontos, acumulado, lat, lon);
                double kmNaRota = proj[0], desvio = proj[1];
                if (desvio > 3) continue; // longe demais da estrada não ajuda
                double aFrente = kmNaRota - kmAtual;
                // prefere posto à frente e perto; atrás só se não houver outro
                double nota = desvio * 3 + Math.max(0, aFrente) * 0.15
                    + (aFrente < -0.5 ? 50 + Math.abs(aFrente) : 0);
                if (nota < melhorNota) {
                    melhorNota = nota;
                    JSONObject end = o.optJSONObject("address");
                    String cidade = end == null ? ""
                        : primeira(end, "city", "town", "municipality", "village");
                    String nome = o.optString("name", "");
                    if (nome.isEmpty()) nome = "posto sem nome no mapa";
                    double dist = Math.hypot(Math.max(0, aFrente), desvio);
                    melhor = new Posto(nome, cidade, lat, lon,
                        kmNaRota, desvio, dist);
                }
            }
            return melhor;
        } catch (Exception e) {
            return null;
        }
    }

    // ================= paradas reais sobre a rota =================

    /** Lugar candidato do OpenStreetMap perto de um alvo de parada. */
    private static class Candidato {
        String nome = "", tipo = "", cidade = "", uf = "", extra = "";
        double lat, lon;
        String chave() {
            return String.format(Locale.US, "%.4f,%.4f", lat, lon);
        }
    }

    /**
     * Monta as paradas: saída, uma pausa real a cada ~2h e chegada.
     * O lugar escolhido é o mais perto da LINHA da rota (desvio pequeno)
     * e do km alvo; o marcador fica no lugar, não solto no mapa.
     */
    static List<Plano.Ponto> buscarParadasReais(Plano.RotaAtual r) {
        List<Double> alvos = Plano.alvosParada(r);
        List<Plano.Ponto> lista = new ArrayList<>();
        lista.add(new Plano.Ponto(r.origemNome + " (saída)", 0, "🏁 saída", false,
            r.origemLat, r.origemLon));
        if (alvos.isEmpty()) {
            lista.add(new Plano.Ponto(r.destinoNome + " (chegada)", r.distanciaKm,
                "🏁 destino", false, r.destinoLat, r.destinoLon));
            return lista;
        }
        double[] acumulado = Plano.kmAcumulado(r.pontos);
        List<double[]> alvosPos = new ArrayList<>();
        for (double kmAlvo : alvos) {
            alvosPos.add(Plano.posicaoNoKm(r.pontos, acumulado, kmAlvo));
        }

        List<Candidato> candidatos = candidatosOverpass(alvosPos);
        if (candidatos.isEmpty()) candidatos = candidatosNominatim(r, alvos, alvosPos);

        Set<String> usados = new HashSet<>();
        for (int a = 0; a < alvos.size(); a++) {
            double kmAlvo = alvos.get(a);
            double[] posAlvo = alvosPos.get(a);
            Candidato melhor = null;
            double[] melhorProj = null;
            double melhorNota = Double.MAX_VALUE;
            // faixas: primeiro perto da rota e do km alvo; relaxa se não achar
            double[][] faixas = {{3, 50}, {6, 70}, {12, 90}};
            for (double[] faixa : faixas) {
                for (Candidato c : candidatos) {
                    if (usados.contains(c.chave())) continue;
                    double[] proj = Plano.projetarNaRota(r.pontos, acumulado, c.lat, c.lon);
                    double desvio = proj[1];
                    double diffKm = Math.abs(proj[0] - kmAlvo);
                    if (desvio > faixa[0] || diffKm > faixa[1]) continue;
                    double nota = desvio * 2.5 + diffKm * 0.22
                        - ("fuel".equals(c.tipo) ? 1.2
                            : ("place".equals(c.tipo) ? 0 : 0.6))
                        - (c.nome.isEmpty() ? 0 : 0.4);
                    if (nota < melhorNota) {
                        melhorNota = nota;
                        melhor = c;
                        melhorProj = proj;
                    }
                }
                if (melhor != null) break;
            }

            if (melhor != null) {
                usados.add(melhor.chave());
                if (melhor.cidade.isEmpty() && !"place".equals(melhor.tipo)) {
                    String[] cidadeUf = cidadeDoPonto(melhor.lat, melhor.lon);
                    melhor.cidade = cidadeUf[0];
                    if (melhor.uf.isEmpty()) melhor.uf = cidadeUf[1];
                }
                String nomeCidade = melhor.cidade.isEmpty()
                    ? (melhor.nome.isEmpty() ? ""
                                             : melhor.nome)
                    : melhor.cidade + (melhor.uf.isEmpty() ? "" : ", " + melhor.uf);
                String local = melhor.nome.isEmpty()
                    ? ("fuel".equals(melhor.tipo) ? "posto sem nome no mapa"
                        : "place".equals(melhor.tipo) ? "cidade na rota"
                        : "restaurante sem nome no mapa")
                    : (nomeCidade.equals(melhor.nome)
                        ? ("fuel".equals(melhor.tipo) ? "posto de combustível"
                            : "place".equals(melhor.tipo) ? "cidade na rota"
                            : "restaurante")
                        : melhor.nome);
                lista.add(new Plano.Ponto(nomeCidade, local,
                    melhorProj[0], melhorProj[1], servicosDe(melhor),
                    true, true, true,
                    melhor.lat, melhor.lon, melhorProj[2], melhorProj[3]));
            } else {
                // nada mapeado perto: ponto da rota + cidade real do trecho,
                // dizendo honestamente que não achou lugar confirmado
                String[] cidadeUf = cidadeDoPonto(posAlvo[0], posAlvo[1]);
                String nomeCidade = cidadeUf[0].isEmpty()
                    ? "Parada no km " + Math.round(kmAlvo)
                    : cidadeUf[0] + (cidadeUf[1].isEmpty() ? "" : ", " + cidadeUf[1]);
                lista.add(new Plano.Ponto(nomeCidade, "", kmAlvo, 0,
                    "⚠️ não achei posto/restaurante mapeado perto daqui no "
                        + "OpenStreetMap — pare numa cidade próxima deste km",
                    true, false, true, posAlvo[0], posAlvo[1], posAlvo[0], posAlvo[1]));
            }
        }
        lista.add(new Plano.Ponto(r.destinoNome + " (chegada)", r.distanciaKm,
            "🏁 destino", false, r.destinoLat, r.destinoLon));
        return lista;
    }

    /** Serviços só pelo que consta no mapa aberto — banheiro não se inventa. */
    private static String servicosDe(Candidato c) {
        String base;
        switch (c.tipo) {
            case "fuel": base = "⛽ posto de combustível"; break;
            case "restaurant": base = "🍽 restaurante"; break;
            case "fast_food": base = "🍔 lanchonete"; break;
            case "cafe": base = "☕ café"; break;
            case "place": base = "🏘 cidade na rota"; break;
            default: base = "📍 lugar na rota"; break;
        }
        if (!c.extra.isEmpty()) base += " · " + c.extra;
        else if ("fuel".equals(c.tipo) || "restaurant".equals(c.tipo)) {
            base += " · 🚻 banheiro não consta no mapa";
        }
        return base;
    }

    /** Overpass: uma consulta só para todos os alvos. Vazio se fora do ar. */
    private static List<Candidato> candidatosOverpass(List<double[]> alvosPos) {
        List<Candidato> lista = new ArrayList<>();
        try {
            StringBuilder q = new StringBuilder("[out:json][timeout:20];(");
            for (double[] pos : alvosPos) {
                q.append(String.format(Locale.US,
                    "nwr[\"amenity\"~\"^(fuel|restaurant|fast_food|cafe)$\"]"
                        + "(around:20000,%f,%f);", pos[0], pos[1]));
                q.append(String.format(Locale.US,
                    "node[\"place\"~\"^(city|town|village)$\"]"
                        + "(around:20000,%f,%f);", pos[0], pos[1]));
            }
            q.append(");out center tags;");
            String corpo = "data=" + URLEncoder.encode(q.toString(), "UTF-8");
            String resposta;
            try {
                resposta = requisitar(
                    "https://overpass-api.de/api/interpreter", corpo, 15000);
            } catch (Exception principalFora) {
                resposta = requisitar(
                    "https://overpass.kumi.systems/api/interpreter", corpo, 15000);
            }
            JSONObject j = new JSONObject(resposta);
            JSONArray elementos = j.optJSONArray("elements");
            if (elementos == null) return lista;
            Set<String> vistos = new HashSet<>();
            for (int i = 0; i < elementos.length(); i++) {
                JSONObject e = elementos.getJSONObject(i);
                JSONObject tags = e.optJSONObject("tags");
                if (tags == null) continue;
                JSONObject centro = e.optJSONObject("center");
                double lat = centro != null ? centro.optDouble("lat") : e.optDouble("lat");
                double lon = centro != null ? centro.optDouble("lon") : e.optDouble("lon");
                if (lat == 0 && lon == 0) continue;
                Candidato c = new Candidato();
                c.lat = lat; c.lon = lon;
                c.tipo = tags.optString("amenity", "");
                if (c.tipo.isEmpty() && !tags.optString("place", "").isEmpty()) {
                    c.tipo = "place";
                }
                c.nome = tags.optString("name", "");
                if (c.nome.isEmpty()) c.nome = tags.optString("brand", "");
                c.cidade = tags.optString("addr:city", tags.optString("addr:town", ""));
                if ("yes".equals(tags.optString("toilets", ""))) {
                    c.extra = "🚻 banheiro (consta no mapa)";
                }
                if (vistos.add(c.chave())) lista.add(c);
            }
        } catch (Exception ignorado) {
            // Overpass fora do ar/lento: quem chama usa o Nominatim
            return new ArrayList<>();
        }
        return lista;
    }

    /**
     * Reserva: busca de posto/restaurante no Nominatim ao redor de cada
     * alvo. Se vier pouco (interior pouco mapeado), segunda passada com
     * caixa maior e cidades/vilas, para a parada sair nomeada.
     */
    private static List<Candidato> candidatosNominatim(Plano.RotaAtual r,
                                                       List<Double> alvos,
                                                       List<double[]> alvosPos) {
        List<Candidato> lista = new ArrayList<>();
        Set<String> vistos = new HashSet<>();
        candidatosNominatimCaixa(alvosPos, 0.22,
            new String[][]{{"[fuel]", "fuel"}, {"[restaurant]", "restaurant"}},
            lista, vistos);
        // segunda passada direcionada: só nos alvos que ficaram sem
        // candidato perto da rota (caixa maior + cidades/vilas)
        double[] acumulado = Plano.kmAcumulado(r.pontos);
        List<double[]> descobertos = new ArrayList<>();
        for (int a = 0; a < alvos.size(); a++) {
            boolean coberto = false;
            for (Candidato c : lista) {
                double[] proj = Plano.projetarNaRota(r.pontos, acumulado, c.lat, c.lon);
                if (proj[1] <= 12 && Math.abs(proj[0] - alvos.get(a)) <= 90) {
                    coberto = true;
                    break;
                }
            }
            if (!coberto) descobertos.add(alvosPos.get(a));
        }
        if (!descobertos.isEmpty()) {
            candidatosNominatimCaixa(descobertos, 0.4,
                new String[][]{{"[fuel]", "fuel"}, {"[restaurant]", "restaurant"},
                    {"[city]", "place"}, {"[town]", "place"}},
                lista, vistos);
        }
        return lista;
    }

    private static void candidatosNominatimCaixa(List<double[]> alvosPos, double caixa,
                                                 String[][] buscas,
                                                 List<Candidato> lista,
                                                 Set<String> vistos) {
        for (double[] pos : alvosPos) {
            String viewbox = String.format(Locale.US, "%f,%f,%f,%f",
                pos[1] - caixa, pos[0] + caixa, pos[1] + caixa, pos[0] - caixa);
            for (String[] busca : buscas) {
                JSONArray arr = null;
                for (int tentativa = 0; tentativa < 2 && arr == null; tentativa++) {
                    try {
                        esperarNominatim();
                        String url = "https://nominatim.openstreetmap.org/search"
                            + "?format=jsonv2&limit=30&countrycodes=br&bounded=1"
                            + "&addressdetails=1&accept-language=pt-BR&viewbox=" + viewbox
                            + "&q=" + URLEncoder.encode(busca[0], "UTF-8");
                        arr = new JSONArray(get(url));
                    } catch (Exception oscilou) {
                        dormir(2500); // tenta de novo uma vez
                    }
                }
                try {
                    if (arr == null) continue;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        Candidato c = new Candidato();
                        c.lat = o.getDouble("lat");
                        c.lon = o.getDouble("lon");
                        c.tipo = o.optString("type", busca[1]);
                        if ("place".equals(o.optString("class", ""))
                                || "city".equals(c.tipo) || "town".equals(c.tipo)
                                || "village".equals(c.tipo)) {
                            c.tipo = "place";
                            if (c.nome.isEmpty()) c.nome = o.optString("name", "");
                        }
                        c.nome = o.optString("name", "");
                        JSONObject end = o.optJSONObject("address");
                        if (end != null) {
                            c.cidade = primeira(end, "city", "town", "municipality", "village");
                            c.uf = ufDe(end);
                        }
                        if ("place".equals(c.tipo) && !c.nome.isEmpty()) {
                            c.cidade = c.nome;
                        }
                        if (vistos.add(c.chave())) lista.add(c);
                    }
                } catch (Exception ignorado) {
                    // sem internet: lista pode vir vazia e a parada vira reserva
                }
            }
        }
    }

    /** Cidade/UF reais de um ponto, via Nominatim reverso. {"",""} se falhar. */
    private static String[] cidadeDoPonto(double lat, double lon) {
        try {
            esperarNominatim();
            String url = String.format(Locale.US,
                "https://nominatim.openstreetmap.org/reverse"
                    + "?format=jsonv2&zoom=10&addressdetails=1"
                    + "&accept-language=pt-BR&lat=%f&lon=%f", lat, lon);
            JSONObject j = new JSONObject(get(url));
            JSONObject end = j.optJSONObject("address");
            if (end == null) return new String[]{"", ""};
            return new String[]{
                primeira(end, "municipality", "city", "town", "village", "county"),
                ufDe(end)};
        } catch (Exception e) {
            return new String[]{"", ""};
        }
    }

    private static String primeira(JSONObject o, String... chaves) {
        for (String chave : chaves) {
            String v = o.optString(chave, "");
            if (!v.isEmpty()) return v;
        }
        return "";
    }

    private static String ufDe(JSONObject endereco) {
        String iso = endereco.optString("ISO3166-2-lvl4", "");
        return iso.startsWith("BR-") ? iso.substring(3) : "";
    }

    /** Douglas-Peucker simples para a geometria caber leve no aparelho. */
    private static List<double[]> simplificar(List<double[]> pts, double tolerancia) {
        if (pts.size() <= 2) return pts;
        boolean[] manter = new boolean[pts.size()];
        manter[0] = manter[pts.size() - 1] = true;
        simplificarTrecho(pts, 0, pts.size() - 1, tolerancia, manter);
        List<double[]> saida = new ArrayList<>();
        for (int i = 0; i < pts.size(); i++) if (manter[i]) saida.add(pts.get(i));
        return saida;
    }

    private static void simplificarTrecho(List<double[]> pts, int ini, int fim,
                                          double tolerancia, boolean[] manter) {
        if (fim <= ini + 1) return;
        double[] a = pts.get(ini), b = pts.get(fim);
        double dx = b[1] - a[1], dy = b[0] - a[0];
        double comp = Math.hypot(dx, dy);
        double maior = 0;
        int indice = -1;
        for (int i = ini + 1; i < fim; i++) {
            double[] p = pts.get(i);
            double dist = comp == 0
                ? Math.hypot(p[1] - a[1], p[0] - a[0])
                : Math.abs(dy * p[1] - dx * p[0] + b[1] * a[0] - b[0] * a[1]) / comp;
            if (dist > maior) { maior = dist; indice = i; }
        }
        if (indice > 0 && maior > tolerancia) {
            manter[indice] = true;
            simplificarTrecho(pts, ini, indice, tolerancia, manter);
            simplificarTrecho(pts, indice, fim, tolerancia, manter);
        }
    }
}
