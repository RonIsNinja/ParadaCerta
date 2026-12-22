// GET /api/route?from=lat,lon&to=lat,lon&avoid=unpaved,toll,ferry&fastest=1&alternatives=2
// Rota TomTom normalizada. Allowlist fechada de parâmetros.
import {
  chamarTomTom, dentroDoLimite, responderJson, erro, chaveTomTom,
} from "../lib/proxy.js";

const EVITAR = {
  unpaved: "unpavedRoads",
  toll: "tollRoads",
  ferry: "ferries",
};

function ponto(valor) {
  const partes = String(valor || "").split(",");
  if (partes.length !== 2) return null;
  const lat = Number(partes[0]);
  const lon = Number(partes[1]);
  if (!Number.isFinite(lat) || !Number.isFinite(lon)) return null;
  if (lat < -90 || lat > 90 || lon < -180 || lon > 180) return null;
  return { lat, lon };
}

export default async function handler(req, res) {
  if (req.method !== "GET") return erro(res, 405, "method_not_allowed", "Use GET.");
  if (!dentroDoLimite(req, "route", 60)) {
    return erro(res, 429, "rate_limited", "Muitos cálculos seguidos; espere um pouco.");
  }
  const origem = ponto(req.query.from);
  const destino = ponto(req.query.to);
  if (!origem || !destino) {
    return erro(res, 400, "invalid_points", "from/to precisam ser lat,lon válidos.");
  }
  const evitar = String(req.query.avoid || "")
    .split(",").map((s) => s.trim()).filter(Boolean);
  if (evitar.some((e) => !EVITAR[e])) {
    return erro(res, 400, "invalid_avoid", "avoid aceita só unpaved,toll,ferry.");
  }
  const alternativas = Math.min(2, Math.max(0, Number(req.query.alternatives) || 0));
  const fastest = req.query.fastest !== "0";

  if (!chaveTomTom()) {
    return erro(res, 503, "tomtom_not_configured",
      "Proxy sem TOMTOM_API_KEY configurada no servidor.");
  }

  const params = new URLSearchParams({
    routeType: fastest ? "fastest" : "shortest",
    traffic: "true",
    travelMode: "car",
    instructionsType: "text",
    language: "pt-BR",
    maxAlternatives: String(alternativas),
  });
  // sectionType é parâmetro repetido na TomTom (vírgula dá 400)
  for (const tipo of ["toll", "ferry", "unpaved"]) params.append("sectionType", tipo);
  if (evitar.length) params.set("avoid", evitar.map((e) => EVITAR[e]).join(","));

  let dados;
  try {
    dados = await chamarTomTom(
      `/routing/1/calculateRoute/${origem.lat},${origem.lon}:${destino.lat},${destino.lon}/json?${params}`);
  } catch (e) {
    return erro(res, 502, "tomtom_error", "A TomTom não respondeu ao cálculo de rota.");
  }

  const rotas = (dados.routes || []).map((rota) => {
    const pontos = [];
    for (const leg of rota.legs || []) {
      for (const pt of leg.points || []) pontos.push([pt.latitude, pt.longitude]);
    }
    const instrucoes = (rota.guidance?.instructions || []).map((ins) => ({
      km: (ins.routeOffsetInMeters || 0) / 1000,
      manobra: ins.maneuver || "",
      texto: ins.message || "",
      rua: ins.street || "",
    }));
    const secoes = (rota.sections || []).map((s) => ({
      tipo: s.sectionType || "",
      inicio: s.startPointIndex ?? null,
      fim: s.endPointIndex ?? null,
    }));
    return {
      distanciaM: rota.summary?.lengthInMeters ?? null,
      duracaoS: rota.summary?.travelTimeInSeconds ?? null,
      atrasoTrafegoS: rota.summary?.trafficDelayInSeconds ?? 0,
      pontos,
      instrucoes,
      secoes,
    };
  }).filter((r) => r.pontos.length >= 2);

  if (rotas.length === 0) {
    return erro(res, 404, "no_route", "Nenhuma rota de carro entre esses pontos.");
  }
  return responderJson(res, 200, { fonte: "tomtom-proxy", rotas });
}
