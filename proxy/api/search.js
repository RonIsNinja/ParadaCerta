// GET /api/search?q=<consulta>&lat=&lon=&limit=
// Busca principiada: várias estratégias TomTom em paralelo (fuzzy, POI,
// categoria, variantes genéricas), fusão/dedupe/reranqueamento no proxy.
// Allowlist fechada: o cliente só manda consulta e posição opcional.
import {
  interpretarConsulta, variantes, fundirResultados,
} from "../lib/busca.js";
import {
  chamarTomTom, dentroDoLimite, cacheGet, cacheSet,
  responderJson, erro, numeroValido, chaveTomTom,
} from "../lib/proxy.js";

function converter(resultados) {
  return (resultados || []).map((r) => {
    const poi = r.poi || {};
    const end = r.address || {};
    let nome = poi.name || "";
    if (!nome) {
      nome = end.streetNumber
        ? `${end.streetName || ""}, ${end.streetNumber}`.replace(/^, /, "")
        : (end.streetName || end.municipality || "");
    }
    return {
      nome,
      detalhe: end.freeformAddress || "",
      tipo: r.type || "",
      lat: r.position?.lat,
      lon: r.position?.lon,
      scoreProvedor: r.score || 0,
      categorias: poi.categories || [],
    };
  }).filter((r) => r.nome);
}

async function estrategia(tipo, consulta, bias, limite) {
  const params = new URLSearchParams({
    countrySet: "BR", limit: String(limite), language: "pt-BR",
  });
  if (bias) {
    params.set("lat", String(bias.lat));
    params.set("lon", String(bias.lon));
  }
  if (tipo === "search") params.set("typeahead", "true");
  const caminho = `/search/2/${tipo}/${encodeURIComponent(consulta)}.json?${params}`;
  const dados = await chamarTomTom(caminho);
  return converter(dados.results);
}

export default async function handler(req, res) {
  if (req.method !== "GET") return erro(res, 405, "method_not_allowed", "Use GET.");
  if (!dentroDoLimite(req, "search", 60)) {
    return erro(res, 429, "rate_limited", "Muitas buscas seguidas; espere um pouco.");
  }
  const q = String(req.query.q || "").trim();
  if (q.length < 2 || q.length > 120) {
    return erro(res, 400, "invalid_query", "Consulta precisa ter de 2 a 120 caracteres.");
  }
  const lat = req.query.lat != null ? numeroValido(req.query.lat, -90, 90) : null;
  const lon = req.query.lon != null ? numeroValido(req.query.lon, -180, 180) : null;
  if ((req.query.lat != null && lat == null) || (req.query.lon != null && lon == null)) {
    return erro(res, 400, "invalid_position", "lat/lon fora do intervalo válido.");
  }
  const limite = Math.min(10, Math.max(1, Number(req.query.limit) || 8));
  const bias = lat != null && lon != null ? { lat, lon } : null;

  const chaveCache = `search:${q.toLowerCase()}|${bias ? `${lat.toFixed(2)},${lon.toFixed(2)}` : ""}|${limite}`;
  const emCache = cacheGet(chaveCache);
  if (emCache) return responderJson(res, 200, emCache, 300);

  if (!chaveTomTom()) {
    return erro(res, 503, "tomtom_not_configured",
      "Proxy sem TOMTOM_API_KEY configurada no servidor.");
  }

  const consulta = interpretarConsulta(q);
  const tarefas = [
    estrategia("search", q, bias, limite),
    estrategia("poiSearch", q, bias, limite),
  ];
  for (const variante of variantes(consulta).slice(1, 3)) {
    tarefas.push(estrategia("search", variante, bias, limite));
  }
  // Categoria só quando a intenção é genérica ("farmácia Horizonte"):
  // com nome específico ("Shopping Iguatemi Fortaleza") ela polui a lista
  // com lugares da categoria perto do usuário.
  const tokensNome = consulta.tokens.filter(
    (t) => t !== consulta.uf.toLowerCase()
      && !(consulta.cidade && t === consulta.cidade.toLowerCase()));
  if (consulta.categoria && tokensNome.length <= 2) {
    tarefas.push(estrategia("categorySearch", consulta.categoria, bias, limite));
  }

  const assentadas = await Promise.allSettled(tarefas);
  const listas = assentadas
    .filter((a) => a.status === "fulfilled")
    .map((a) => a.value);
  if (listas.length === 0) {
    return erro(res, 502, "tomtom_error", "A TomTom não respondeu à busca.");
  }

  const fundidos = fundirResultados(consulta, listas, bias).slice(0, limite);
  const corpo = {
    fonte: "tomtom-proxy",
    consulta: { cidade: consulta.cidade, uf: consulta.uf, categoria: consulta.categoria },
    resultados: fundidos.map((r) => ({
      nome: r.nome,
      detalhe: r.detalhe,
      tipo: r.tipo,
      lat: r.lat,
      lon: r.lon,
      aproximado: r.aproximado,
      distanciaKm: r.distanciaKm == null ? null
        : Math.round(r.distanciaKm * 10) / 10,
    })),
  };
  cacheSet(chaveCache, corpo, 5 * 60_000);
  return responderJson(res, 200, corpo, 300);
}
