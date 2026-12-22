# Proxy TomTom do ParadaCerta (v0.13)

Servidorzinho na Vercel entre o app e a TomTom. A chave TomTom vive
**só aqui, no servidor**, em variável de ambiente — nunca no APK, nunca
no GitHub, e o usuário final não cria chave nem conta nenhuma.

Produção: `https://paradacerta-proxy.vercel.app`

## Endpoints (allowlist fechada)

| Endpoint | O que faz |
|---|---|
| `GET /api/health` | Diz se está de pé e se a chave foi configurada (nunca o valor) |
| `GET /api/search?q=&lat=&lon=&limit=` | Busca principiada: fuzzy + POI + variantes genéricas (+ categoria quando a intenção é genérica) em paralelo, fusão/dedupe/reranqueamento, incerto marcado `aproximado` |
| `GET /api/route?from=lat,lon&to=lat,lon&avoid=unpaved,toll,ferry&fastest=1&alternatives=2` | Rota TomTom normalizada (pontos, instruções pt-BR, seções pedágio/balsa/terra) |
| `GET /api/tile/{z}/{x}/{y}.png` | Tile raster TomTom Orbis (street-light, 256px), cache na CDN |

Proteções: validação de entrada em todos os endpoints, rate-limit
básico por IP (busca/rota 60/min, tiles 900/min), cache curto de busca
(5 min) e de tile (CDN 1 dia + memória 1h), uma nova tentativa em 429
da TomTom, e nenhuma resposta vaza a chave.

## Configurar a chave (passo do Ronis, uma vez)

1. Abra [vercel.com](https://vercel.com) → projeto **paradacerta-proxy**
   → **Settings** → **Environment Variables**.
2. Adicione: nome `TOMTOM_API_KEY`, valor = a sua chave TomTom,
   ambientes **Production** (e Preview se quiser).
3. Salve e faça **Redeploy** do último deployment (Deployments → ⋯ →
   Redeploy), porque variável nova só entra em deployment novo.
4. Confira: `https://paradacerta-proxy.vercel.app/api/health` deve
   responder `"tomtomConfigurada": true`.

Sem a variável, busca/rota/tile respondem `503 tomtom_not_configured`
e o app cai para a reserva (mapa aberto) avisando em toast.

## Testes

```bash
npm test   # entendimento da consulta + fusão/reranqueamento
```

## Deploy

O código desta pasta é o projeto Vercel `paradacerta-proxy`
(sem framework, funções Node em `api/`). Publicar = enviar estes
arquivos como deployment de produção do projeto.
