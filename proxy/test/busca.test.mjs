import test from "node:test";
import assert from "node:assert/strict";
import {
  normalizar, interpretarConsulta, variantes, fundirResultados, acronimo,
} from "../lib/busca.js";

test("normalizar tira acento e pontuação", () => {
  assert.equal(normalizar("Planta Automotiva do Ceará!"),
    "planta automotiva do ceara");
});

test("interpretar cidade e UF depois da vírgula", () => {
  const c = interpretarConsulta("Shopping Iguatemi, Fortaleza CE");
  assert.equal(c.cidade, "Fortaleza");
  assert.equal(c.uf, "CE");
  assert.equal(c.categoria, "shopping center");
});

test("interpretar estado por extenso e sigla digitada", () => {
  const c = interpretarConsulta("UFC Fortaleza Ceará");
  assert.equal(c.uf, "CE");
  assert.deepEqual(c.siglas, ["ufc"]);
});

test("acrônimo genérico das palavras significativas", () => {
  assert.equal(acronimo("planta automotiva do ceara"), "pac");
  assert.equal(acronimo("universidade federal do ceara"), "ufc");
});

test("variantes incluem sinônimo de categoria, sem lugar específico", () => {
  const c = interpretarConsulta("fabrica de automoveis Horizonte");
  const vs = variantes(c).join(" | ");
  assert.match(vs, /planta|industria/);
});

test("fusão deduplica, reranqueia e marca aproximado", () => {
  const consulta = interpretarConsulta("shopping iguatemi fortaleza");
  const listas = [
    [{ nome: "Shopping Iguatemi Bosque", detalhe: "Fortaleza",
       tipo: "POI", lat: -3.74, lon: -38.47, scoreProvedor: 0.9 }],
    [{ nome: "Shopping Iguatemi Bosque", detalhe: "Fortaleza",
       tipo: "POI", lat: -3.74, lon: -38.47, scoreProvedor: 0.8 },
     { nome: "Lugar Qualquer", detalhe: "Longe",
       tipo: "POI", lat: -10, lon: -50, scoreProvedor: 0.2 }],
  ];
  const r = fundirResultados(consulta, listas, { lat: -3.73, lon: -38.52 });
  assert.equal(r.length, 2);
  assert.equal(r[0].nome, "Shopping Iguatemi Bosque");
  assert.equal(r[0].aproximado, false);
  assert.equal(r[1].aproximado, true);
});

test("sigla digitada casa com nome igual", () => {
  const consulta = interpretarConsulta("UFC");
  const r = fundirResultados(consulta, [
    [{ nome: "UFC", detalhe: "Fortaleza", tipo: "POI",
       lat: -3.74, lon: -38.57, scoreProvedor: 0.5 }],
  ], null);
  assert.equal(r[0].aproximado, false);
});

test("cidade exata vence rua homônima perto", () => {
  const consulta = interpretarConsulta("Novo Oriente CE");
  const r = fundirResultados(consulta, [
    [{ nome: "Novo Oriente", detalhe: "Maracanaú", tipo: "POI",
       lat: -3.87, lon: -38.62, scoreProvedor: 0.9 }],
    [{ nome: "Novo Oriente", detalhe: "Novo Oriente", tipo: "Geography",
       lat: -5.53, lon: -40.77, scoreProvedor: 0.5 }],
  ], { lat: -4.0984, lon: -38.5147 });
  assert.equal(r[0].tipo, "Geography");
});
