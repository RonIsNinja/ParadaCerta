package br.ronis.paradacerta;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Base LOCAL de lugares conhecidos do Ceará/Brasil que faltam no mapa
 * aberto (OpenStreetMap) ou trocaram de nome e o mapa ainda não pegou.
 *
 * v0.8: nasceu do teste do Ronis — "planta automotiva do Ceará" não
 * constava no OpenStreetMap, mas Waze/Google/Uber acham pelo nome
 * completo e pela sigla PACE. Aqui o lugar entra uma vez, com todos os
 * nomes pelos quais as pessoas procuram (nome novo, nome antigo, sigla),
 * e a busca acha no topo, sem selo de aproximado — inclusive offline,
 * porque a base vai dentro do app.
 *
 * COMO ADICIONAR UM LUGAR NOVO: copie um bloco da lista LUGARES abaixo e
 * troque nome, detalhe (endereço como aparece no resultado), tipo
 * (ícone na busca), latitude/longitude e aliases. Alias bom é o nome
 * como a pessoa fala: completo, curto, sigla e nome antigo. Acento e
 * maiúscula não importam ("PACE", "pace" e "Pace" são o mesmo), nem a
 * ordem das palavras ("Ceará planta automotiva" também acha).
 */
final class LugaresConhecidos {

    static final class LugarLocal {
        final String nome;     // como aparece no topo do resultado
        final String detalhe;  // endereço/linha de detalhe do resultado
        final String tipo;     // ícone na busca (industrial, mall, ...)
        final double lat, lon;
        final String[] aliases;
        int pontos;            // força do casamento com a busca (interno)

        LugarLocal(String nome, String detalhe, String tipo,
                   double lat, double lon, String... aliases) {
            this.nome = nome;
            this.detalhe = detalhe;
            this.tipo = tipo;
            this.lat = lat;
            this.lon = lon;
            this.aliases = aliases;
        }
    }

    // ================= a base (editável) =================
    // Coordenadas conferidas; endereço como o motorista conhece.
    private static final LugarLocal[] LUGARES = {

        // PACE — Planta Automotiva do Ceará (antiga fábrica da Troller),
        // BR-116, Horizonte/CE. Inaugurada em dezembro de 2025; no
        // OpenStreetMap ainda consta só a Produção Troller no mesmo polo.
        new LugarLocal(
            "PACE — Planta Automotiva do Ceará",
            "BR-116 · Horizonte/CE · antiga fábrica da Troller",
            "industrial",
            -4.080379, -38.499726,
            "PACE",
            "Planta Automotiva do Ceará",
            "planta automotiva",
            "polo automotivo do Ceará",
            "polo automotivo",
            "fábrica da Troller",
            "fabrica troller",
            "Troller Horizonte",
            "antiga fábrica da Troller",
            "PACE Horizonte"),

        // Próximos lugares entram aqui, no mesmo formato. Exemplo:
        // new LugarLocal("Nome como aparece", "Rua · Cidade/UF", "mall",
        //     -3.000000, -38.000000,
        //     "sigla", "nome completo", "nome antigo", "como o povo fala"),
    };

    private LugaresConhecidos() {}

    // palavras vazias: não identificam lugar nenhum
    private static final Set<String> VAZIAS = new HashSet<>(Arrays.asList(
        "do", "da", "de", "dos", "das", "em", "no", "na", "nos", "nas",
        "ao", "aos", "um", "uma", "o", "a", "os", "as", "e", "para",
        "por", "com", "sem"));

    // palavra genérica sozinha não identifica ("planta" qualquer uma tem;
    // "PACE" e "Troller" identificam). Cidade/estado também não: buscar
    // "Horizonte" ou "Ceará" é buscar a cidade, não um lugar dentro dela.
    // Ao adicionar lugar com cidade no alias, some a cidade aqui.
    private static final Set<String> GENERICAS = new HashSet<>(Arrays.asList(
        "fabrica", "planta", "industria", "shopping", "hospital",
        "mercado", "escola", "igreja", "posto", "restaurante", "hotel",
        "parque", "praia", "aeroporto", "rodoviaria", "universidade",
        "centro", "cidade", "rua", "avenida", "polo",
        "ceara", "horizonte", "fortaleza", "brasil", "ce",
        "aquiraz", "eusebio", "pacajus", "itaitinga", "maracanau",
        "caucaia", "maranguape", "guaiuba"));

    /** Minúsculas, sem acento, só letras/números e espaço simples. */
    static String normalizar(String texto) {
        if (texto == null) return "";
        return Normalizer.normalize(texto, Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "")
            .toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]+", " ")
            .trim()
            .replaceAll(" +", " ");
    }

    /** Palavras que identificam o lugar (sem vazias, sem repetir). */
    static List<String> termos(String texto) {
        List<String> lista = new ArrayList<>();
        for (String palavra : normalizar(texto).split(" ")) {
            if (palavra.length() >= 2 && !VAZIAS.contains(palavra)
                    && !lista.contains(palavra)) {
                lista.add(palavra);
            }
        }
        return lista;
    }

    /**
     * Procura na base local. Devolve só casamento FORTE (nome completo,
     * sigla, nome antigo, ordem trocada, com cidade junto) — nunca
     * chute: quem não casar forte fica para a busca online aproximada.
     * Ordenado do casamento mais forte para o mais fraco.
     */
    static List<LugarLocal> buscar(String consulta) {
        List<LugarLocal> achados = new ArrayList<>();
        String consultaNorm = normalizar(consulta);
        List<String> termosConsulta = termos(consulta);
        if (consultaNorm.isEmpty() || termosConsulta.isEmpty()) return achados;

        for (LugarLocal lugar : LUGARES) {
            int pontos = pontuar(lugar, consultaNorm, termosConsulta);
            if (pontos > 0) {
                LugarLocal copia = new LugarLocal(lugar.nome, lugar.detalhe,
                    lugar.tipo, lugar.lat, lugar.lon, lugar.aliases);
                copia.pontos = pontos;
                achados.add(copia);
            }
        }
        achados.sort((a, b) -> Integer.compare(b.pontos, a.pontos));
        return achados;
    }

    private static int pontuar(LugarLocal lugar, String consultaNorm,
                               List<String> termosConsulta) {
        // tudo que se sabe do lugar, para casamento por conjunto de termos
        Set<String> termosLugar = new HashSet<>();
        termosLugar.addAll(termos(lugar.nome));
        termosLugar.addAll(termos(lugar.detalhe));
        List<List<String>> aliasesTermos = new ArrayList<>();
        for (String alias : lugar.aliases) {
            List<String> t = termos(alias);
            aliasesTermos.add(t);
            termosLugar.addAll(t);
            // 1) nome/sigla exato, como a pessoa digitou
            if (normalizar(alias).equals(consultaNorm)) return 1000;
        }
        if (normalizar(lugar.nome).equals(consultaNorm)) return 1000;

        // 2) alias inteiro dentro da consulta ("pace horizonte",
        //    "planta automotiva ceara"): sobrou só cidade/contexto
        for (List<String> alias : aliasesTermos) {
            if (!alias.isEmpty() && termosConsulta.containsAll(alias)
                    && aliasDistintivo(alias)) {
                return 900 - 10 * (termosConsulta.size() - alias.size());
            }
        }

        // 3) consulta é o começo do nome ("planta automotiva" digitando,
        //    "fabrica troller"): todos os termos estão num alias só
        if (termosConsulta.size() >= 2 || distintivo(termosConsulta.get(0))) {
            for (List<String> alias : aliasesTermos) {
                if (alias.containsAll(termosConsulta)
                        && aliasDistintivo(termosConsulta)) {
                    return 850;
                }
            }
        }

        // 3b) prefixo enquanto digita ("plant", "planta autom", "pac"):
        // cada termo da consulta é começo de um termo de um mesmo alias,
        // com pelo menos um termo distintivo/prefixo de distintivo
        for (List<String> alias : aliasesTermos) {
            boolean casa = true, distintivo = false;
            for (String tc : termosConsulta) {
                boolean achou = false;
                for (String ta : alias) {
                    if (ta.startsWith(tc) && tc.length() >= 3) {
                        achou = true;
                        if (distintivo(ta)) distintivo = true;
                    }
                }
                if (!achou) { casa = false; break; }
            }
            if (casa && distintivo) return 840;
        }

        // 4) ordem trocada / palavras espalhadas entre nome, detalhe e
        //    aliases ("ceara planta automotiva", "troller br 116"):
        //    todos os termos da consulta constam do lugar
        if (termosConsulta.size() >= 2
                && termosLugar.containsAll(termosConsulta)
                && aliasDistintivo(termosConsulta)) {
            return 800;
        }
        return 0;
    }

    /** Termo que identifica sozinho: não é genérico nem curto demais. */
    private static boolean distintivo(String termo) {
        return termo.length() >= 4 && !GENERICAS.contains(termo);
    }

    /** Conjunto identifica se tem pelo menos um termo distintivo. */
    private static boolean aliasDistintivo(List<String> termos) {
        for (String t : termos) if (distintivo(t)) return true;
        return false;
    }
}
