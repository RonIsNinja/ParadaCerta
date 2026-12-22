// Entendimento genérico da consulta + fusão/reranqueamento de resultados.
// Sem nenhum lugar específico: nada aqui conhece PACE nem qualquer POI.
// A ideia é principiado, não tampa-buraco: normalização, siglas,
// sinônimos de categoria, cidade/UF e várias estratégias de recuperação.

const PARADAS = new Set([
  "do", "da", "de", "dos", "das", "em", "no", "na", "nos", "nas", "ao",
  "aos", "um", "uma", "o", "a", "os", "as", "e", "para", "por", "com",
  "sem", "the", "of",
]);

const UFS = new Set([
  "ac", "al", "ap", "am", "ba", "ce", "df", "es", "go", "ma", "mt", "ms",
  "mg", "pa", "pb", "pr", "pe", "pi", "rj", "rn", "rs", "ro", "rr", "sc",
  "sp", "se", "to",
]);

const ESTADOS = {
  "ceara": "CE", "sao paulo": "SP", "rio de janeiro": "RJ",
  "minas gerais": "MG", "bahia": "BA", "parana": "PR",
  "rio grande do sul": "RS", "pernambuco": "PE", "para": "PA",
  "santa catarina": "SC", "goias": "GO", "maranhao": "MA",
  "paraiba": "PB", "espirito santo": "ES", "amazonas": "AM",
  "mato grosso": "MT", "rio grande do norte": "RN", "alagoas": "AL",
  "piaui": "PI", "distrito federal": "DF", "mato grosso do sul": "MS",
  "sergipe": "SE", "rondonia": "RO", "tocantins": "TO", "acre": "AC",
  "amapa": "AP", "roraima": "RR",
};

// Sinônimos genéricos de categoria (intenção, não lugar).
const SINONIMOS = [
  ["planta", "fabrica", "industria"],
  ["automotiva", "automoveis", "automotivo"],
  ["polo", "distrito industrial"],
  ["posto", "posto de gasolina", "gas station"],
  ["farmacia", "drogaria", "pharmacy"],
  ["hospital", "pronto socorro", "emergencia"],
  ["mercado", "supermercado", "supermarket"],
  ["shopping", "centro comercial", "shopping center"],
  ["aeroporto", "airport"],
  ["rodoviaria", "terminal rodoviario", "bus station"],
  ["escola", "colegio"],
  ["faculdade", "universidade"],
  ["hotel", "hospedagem", "pousada"],
  ["restaurante", "restaurant"],
  ["padaria", "panificadora"],
  ["oficina", "mecanica"],
];

// Intenção de categoria -> termo de categorySearch da TomTom.
const CATEGORIAS = {
  "posto": "gas station",
  "farmacia": "pharmacy",
  "drogaria": "pharmacy",
  "hospital": "hospital",
  "mercado": "supermarket",
  "supermercado": "supermarket",
  "shopping": "shopping center",
  "aeroporto": "airport",
  "hotel": "hotel",
  "pousada": "hotel",
  "restaurante": "restaurant",
  "escola": "school",
  "faculdade": "university",
  "universidade": "university",
  "estacionamento": "parking",
  "banco": "bank",
  "padaria": "bakery",
};

export function normalizar(texto) {
  return String(texto || "")
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, " ")
    .trim()
    .replace(/\s+/g, " ");
}

export function tokensSignificativos(texto) {
  return normalizar(texto)
    .split(" ")
    .filter((t) => t.length >= 2 && !PARADAS.has(t));
}

/** Acrônimo das palavras significativas: "planta automotiva ceara" -> "pac". */
export function acronimo(texto) {
  const tokens = tokensSignificativos(texto).filter((t) => !UFS.has(t));
  if (tokens.length < 2) return "";
  return tokens.map((t) => t[0]).join("");
}

/**
 * Interpreta a consulta: separa cidade/UF (depois da vírgula ou UF/estado
 * no fim), detecta sigla digitada e intenção de categoria.
 */
export function interpretarConsulta(bruta) {
  const original = String(bruta || "").trim();
  const normalizada = normalizar(original);
  let cidade = "";
  let uf = "";

  const partes = original.split(",").map((p) => p.trim()).filter(Boolean);
  if (partes.length >= 2) {
    const ultima = normalizar(partes[partes.length - 1]);
    if (UFS.has(ultima)) {
      uf = ultima.toUpperCase();
      if (partes.length >= 3) cidade = partes[partes.length - 2];
    } else if (ESTADOS[ultima]) {
      uf = ESTADOS[ultima];
      if (partes.length >= 3) cidade = partes[partes.length - 2];
    } else {
      // "Fortaleza CE" numa parte só: cidade + UF
      const tokensUltima = ultima.split(" ");
      const ultimoToken = tokensUltima[tokensUltima.length - 1];
      if (tokensUltima.length >= 2 && UFS.has(ultimoToken)) {
        uf = ultimoToken.toUpperCase();
        cidade = partes[partes.length - 1].replace(/\s+\S+$/, "");
      } else {
        cidade = partes[partes.length - 1];
      }
    }
  }
  if (!uf) {
    const tokens = normalizada.split(" ");
    const ultimo = tokens[tokens.length - 1];
    if (tokens.length >= 2 && UFS.has(ultimo)) uf = ultimo.toUpperCase();
    for (const [nome, sigla] of Object.entries(ESTADOS)) {
      if (normalizada.endsWith(" " + nome)) { uf = sigla; break; }
    }
  }

  // sigla digitada em maiúsculas (PACE, UFC, INSS...)
  const siglas = original.split(/[^A-Za-zÀ-ÿ0-9]+/)
    .filter((t) => t.length >= 2 && t.length <= 8
      && t === t.toUpperCase() && /[A-ZÀ-Þ]/.test(t))
    .map((t) => normalizar(t));

  const tokens = tokensSignificativos(original);
  let categoria = "";
  for (const t of tokens) {
    if (CATEGORIAS[t]) { categoria = CATEGORIAS[t]; break; }
  }

  return {
    original,
    normalizada,
    tokens,
    cidade,
    uf,
    siglas,
    acronimo: acronimo(original),
    categoria,
  };
}

/** Variantes genéricas da consulta para as estratégias de recuperação. */
export function variantes(consulta) {
  const lista = [];
  const vistos = new Set();
  const adicionar = (q) => {
    const chave = normalizar(q);
    if (chave.length >= 2 && !vistos.has(chave)) {
      vistos.add(chave);
      lista.push(q);
    }
  };

  adicionar(consulta.original);
  if (consulta.cidade || consulta.uf) {
    adicionar([consulta.original.split(",")[0].trim(),
      consulta.cidade, consulta.uf].filter(Boolean).join(" "));
  }
  // sinônimos de categoria: troca um termo pelo equivalente genérico
  for (const grupo of SINONIMOS) {
    const presente = grupo.find((s) => consulta.tokens.includes(s));
    if (!presente) continue;
    for (const sinonimo of grupo) {
      if (sinonimo === presente) continue;
      adicionar(consulta.tokens
        .map((t) => (t === presente ? sinonimo : t)).join(" "));
    }
  }
  // acrônimo gerado + cidade/UF: "planta automotiva do ceara" -> "pac ce"
  // (genérico; quem decide se casa é o reranqueamento, com selo de
  // aproximado quando a cobertura é fraca)
  if (consulta.acronimo.length >= 3 && consulta.siglas.length === 0) {
    adicionar([consulta.acronimo.toUpperCase(), consulta.cidade || consulta.uf]
      .filter(Boolean).join(" "));
  }
  return lista.slice(0, 5);
}

function distanciaKm(lat1, lon1, lat2, lon2) {
  const rad = (g) => (g * Math.PI) / 180;
  const dLat = rad(lat2 - lat1);
  const dLon = rad(lon2 - lon1);
  const a = Math.sin(dLat / 2) ** 2
    + Math.cos(rad(lat1)) * Math.cos(rad(lat2)) * Math.sin(dLon / 2) ** 2;
  return 6371 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
}

/** Similaridade simples entre acrônimo da consulta e nome do resultado. */
export function similaridadeAcronimo(consulta, nome) {
  const alvo = normalizar(nome).replace(/ /g, "");
  const candidatos = [consulta.acronimo, ...consulta.siglas].filter(Boolean);
  let melhor = 0;
  for (const c of candidatos) {
    if (!c) continue;
    if (alvo === c) melhor = Math.max(melhor, 1);
    else if (alvo.startsWith(c) || c.startsWith(alvo)) {
      melhor = Math.max(melhor,
        Math.min(alvo.length, c.length) / Math.max(alvo.length, c.length));
    }
  }
  return melhor;
}

/**
 * Funde resultados de várias estratégias, deduplica e reranqueia.
 * Cada resultado: {nome, detalhe, tipo, lat, lon, scoreProvedor}.
 * Marca aproximado quando a cobertura de tokens é fraca — incerteza
 * honesta, nunca afirmar que é o lugar.
 */
export function fundirResultados(consulta, listas, bias) {
  const porChave = new Map();
  for (const lista of listas) {
    for (const r of lista) {
      if (!Number.isFinite(r.lat) || !Number.isFinite(r.lon)) continue;
      const chave = `${normalizar(r.nome)}@${r.lat.toFixed(4)},${r.lon.toFixed(4)}`;
      const existente = porChave.get(chave);
      if (!existente || (r.scoreProvedor || 0) > (existente.scoreProvedor || 0)) {
        porChave.set(chave, { ...r });
      }
    }
  }

  const resultados = [...porChave.values()].map((r) => {
    const nomeNorm = normalizar(`${r.nome} ${r.detalhe || ""}`);
    const tokensNome = new Set(nomeNorm.split(" "));
    const relevantes = consulta.tokens.filter((t) => !UFS.has(t));
    const cobertos = relevantes.filter(
      (t) => tokensNome.has(t)
        || [...tokensNome].some((n) => n.startsWith(t) || t.startsWith(n)));
    const cobertura = relevantes.length
      ? cobertos.length / relevantes.length : 0;
    const acron = similaridadeAcronimo(consulta, r.nome);
    let distancia = null;
    if (bias && Number.isFinite(bias.lat)) {
      distancia = distanciaKm(bias.lat, bias.lon, r.lat, r.lon);
    }
    const decaimento = distancia == null ? 0
      : 8 / (1 + distancia / 25); // perto ajuda, longe não elimina
    // cidade/estado exato ("Novo Oriente CE", "Juazeiro do Norte") não
    // perde para rua homônima perto do usuário
    const nomeSemUf = relevantes.join(" ");
    const bonusGeografia = r.tipo === "Geography"
      && normalizar(r.nome) === nomeSemUf ? 25 : 0;
    const nota = (r.scoreProvedor || 0) * 35
      + cobertura * 45
      + bonusGeografia
      + acron * 18
      + (r.tipo === "POI" ? 4 : 0)
      + decaimento;
    const aproximado = cobertura < 0.5 && acron < 0.8
      && (r.scoreProvedor || 0) < 0.6;
    return { ...r, cobertura, distanciaKm: distancia, nota, aproximado };
  });

  resultados.sort((a, b) => b.nota - a.nota);
  return resultados;
}
