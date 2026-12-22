// GET /api/health — diz se o proxy está de pé e se a chave foi
// configurada no servidor (nunca o valor dela).
import { responderJson, chaveTomTom } from "../lib/proxy.js";

export default function handler(req, res) {
  responderJson(res, 200, {
    ok: true,
    servico: "paradacerta-proxy",
    versao: "0.13",
    tomtomConfigurada: Boolean(chaveTomTom()),
  });
}
