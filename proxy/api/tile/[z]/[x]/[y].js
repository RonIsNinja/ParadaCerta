// GET /api/tile/{z}/{x}/{y}.png — tile raster TomTom (Orbis, street-light)
// via proxy: a chave fica no servidor, o app só vê a imagem.
// Cache: CDN da Vercel + cache curto em memória da instância. No aparelho,
// o app guarda em disco com teto e validade (ver MapaOffline) — cache de
// uso, não pacote offline para redistribuir.
import {
  chamarTomTom, dentroDoLimite, cacheGet, cacheSet, erro, chaveTomTom,
} from "../../../../lib/proxy.js";

export default async function handler(req, res) {
  if (req.method !== "GET") return erro(res, 405, "method_not_allowed", "Use GET.");
  if (!dentroDoLimite(req, "tile", 900)) {
    return erro(res, 429, "rate_limited", "Muitos tiles seguidos; espere um pouco.");
  }
  const z = Number(req.query.z);
  const x = Number(req.query.x);
  const y = Number(String(req.query.y || "").replace(/\.png$/i, ""));
  const maximo = Number.isInteger(z) && z >= 0 && z <= 19 ? 2 ** z : 0;
  if (!maximo || !Number.isInteger(x) || !Number.isInteger(y)
      || x < 0 || y < 0 || x >= maximo || y >= maximo) {
    return erro(res, 400, "invalid_tile", "z/x/y fora do intervalo válido.");
  }
  if (!chaveTomTom()) {
    return erro(res, 503, "tomtom_not_configured",
      "Proxy sem TOMTOM_API_KEY configurada no servidor.");
  }

  const chaveCache = `tile:${z}/${x}/${y}`;
  let png = cacheGet(chaveCache);
  if (!png) {
    try {
      png = await chamarTomTom(
        `/maps/orbis/display/raster/tile/${z}/${x}/${y}?apiVersion=2&style=street-light&tileSize=256`,
        { binario: true });
    } catch (e) {
      return erro(res, 502, "tomtom_error", "A TomTom não respondeu ao tile.");
    }
    cacheSet(chaveCache, png, 60 * 60_000);
  }
  res.statusCode = 200;
  res.setHeader("Content-Type", "image/png");
  res.setHeader("Cache-Control",
    "public, s-maxage=86400, stale-while-revalidate=604800");
  res.end(png);
}
