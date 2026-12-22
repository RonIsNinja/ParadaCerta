// Infra comum do proxy: chave só no servidor, rate-limit básico por IP,
// cache curto em memória e respostas que nunca vazam a chave.

const janelas = new Map(); // ip+balde -> [timestamps]
const cache = new Map(); // chave -> {expira, valor}

export function chaveTomTom() {
  return (process.env.TOMTOM_API_KEY || "").trim();
}

export function ipDoPedido(req) {
  const encaminhado = req.headers["x-forwarded-for"];
  if (typeof encaminhado === "string" && encaminhado) {
    return encaminhado.split(",")[0].trim();
  }
  return req.socket?.remoteAddress || "desconhecido";
}

/** Rate-limit de janela deslizante (por instância; básico de propósito). */
export function dentroDoLimite(req, balde, maximo, janelaMs = 60_000) {
  const agora = Date.now();
  const chave = `${balde}:${ipDoPedido(req)}`;
  const lista = (janelas.get(chave) || []).filter((t) => agora - t < janelaMs);
  if (lista.length >= maximo) {
    janelas.set(chave, lista);
    return false;
  }
  lista.push(agora);
  janelas.set(chave, lista);
  if (janelas.size > 5000) janelas.clear(); // teto de memória simples
  return true;
}

export function cacheGet(chave) {
  const item = cache.get(chave);
  if (!item) return null;
  if (Date.now() > item.expira) {
    cache.delete(chave);
    return null;
  }
  return item.valor;
}

export function cacheSet(chave, valor, ttlMs) {
  if (cache.size > 2000) cache.clear();
  cache.set(chave, { expira: Date.now() + ttlMs, valor });
}

export function responderJson(res, status, corpo, cacheSegundos = 0) {
  res.statusCode = status;
  res.setHeader("Content-Type", "application/json; charset=utf-8");
  res.setHeader("Cache-Control", cacheSegundos > 0
    ? `public, s-maxage=${cacheSegundos}, stale-while-revalidate=60`
    : "no-store");
  res.end(JSON.stringify(corpo));
}

export function erro(res, status, codigo, mensagem) {
  responderJson(res, status, { erro: codigo, mensagem });
}

/**
 * Chama a TomTom com a chave do servidor. Só hosts/caminhos da allowlist
 * interna (quem monta a URL são os endpoints, nunca o cliente).
 */
export async function chamarTomTom(caminhoEQuery, { binario = false } = {}) {
  const chave = chaveTomTom();
  if (!chave) {
    const e = new Error("tomtom_not_configured");
    e.codigo = "tomtom_not_configured";
    throw e;
  }
  const separador = caminhoEQuery.includes("?") ? "&" : "?";
  const url = `https://api.tomtom.com${caminhoEQuery}${separador}key=${encodeURIComponent(chave)}`;
  let resposta = await fetch(url, {
    headers: { "User-Agent": "ParadaCerta-Proxy/0.13" },
    signal: AbortSignal.timeout(20_000),
  });
  if (resposta.status === 429) {
    // limite de requisições por segundo da TomTom: uma nova tentativa
    await new Promise((r) => setTimeout(r, 700));
    resposta = await fetch(url, {
      headers: { "User-Agent": "ParadaCerta-Proxy/0.13" },
      signal: AbortSignal.timeout(20_000),
    });
  }
  if (!resposta.ok) {
    const e = new Error(`tomtom_http_${resposta.status}`);
    e.codigo = "tomtom_error";
    e.status = resposta.status;
    throw e;
  }
  return binario
    ? Buffer.from(await resposta.arrayBuffer())
    : resposta.json();
}

export function numeroValido(valor, min, max) {
  const n = Number(valor);
  return Number.isFinite(n) && n >= min && n <= max ? n : null;
}
