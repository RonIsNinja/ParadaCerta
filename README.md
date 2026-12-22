# ParadaCerta v0.12 — auditoria: areia nunca recomendada, sem parada fantasma

Nascido da ida Horizonte → Novo Oriente (20/12/2026): o Waze travou,
recalculou sozinho e não sugeriu parada. O ParadaCerta faz o contrário:
rota guardada, você decide — e agora serve também para o dia a dia,
para substituir o Waze também em destino perto.

**Feedback do Ronis que gerou a v0.8:** *"a planta automotiva do Ceará
ela é encontrada pelo Waze, é encontrada pelo Google, é encontrada pelo
Uber tanto com o nome de PACE, que são as siglas, quanto com o nome
planta automotiva do Ceará"*. O nome novo ainda não consta no
OpenStreetMap (só a Produção Troller, no mesmo polo) — então o app
ganhou uma base local de lugares conhecidos.

## O que mudou na v0.12

Versão de **correção**, saída de uma auditoria completa do código contra
este README. Nenhuma funcionalidade nova; o que já era regra agora é
garantia de verdade:

- **🛣️ Areia nunca é a recomendada havendo pavimentada.** Antes a
  penalidade era finita (atalho curto de areia podia vencer) e a lista
  era cortada em 4 **antes** de validar a superfície (a pavimentada
  podia nem entrar). Agora todas as candidatas são validadas antes de
  deduplicar/cortar, a deduplicação fica com a mais segura e a ordem é
  por classe: pavimentada verificada → superfície não verificada → com
  terra/areia. Trecho sem registro de superfície no mapa **não** vira
  "✅ sem terra/areia": vira "⚠️ superfície não verificada" (a reserva
  Overpass, que só acha terra conhecida, também não prova asfalto).
  Ao iniciar, terra acima de 50 m, encaixe fora do mapa e superfície
  não verificada (havendo alternativa verificada) pedem decisão —
  inclusive no caminho "manter rota guardada".
- **🛑 Parada sem lugar confirmado nunca aparece.** O cartão "⏸ Pausa
  por volta do km X" saiu do Plano e candidato real sem nome não vira
  "Parada no km X" exibível: fica aviso honesto + botão de recalcular,
  sem recálculo automático em loop a cada abertura.
- **🔀 Sem corrida entre cálculos.** Escolher destino novo durante um
  cálculo não é mais descartado nem mistura barra nova com rota velha;
  resultado antigo é ignorado, e paradas da rota antiga não salvam por
  cima da nova. Erro inesperado não trava mais a tela em "Calculando…"
  (vale também para a busca, cujo resultado velho não sobrescreve o
  termo novo).
- **📍 Posição honesta.** Última posição do GPS só vale se recente
  (<2 min) e razoável; "Minha posição" sem GPS aguarda em vez de usar
  a origem da rota guardada; arquivo de rota corrompido não ressuscita
  a rota padrão Horizonte→Novo Oriente. Localização aproximada conta
  como GPS degradado, não como ausência.
- **🔋 Ciclo de vida.** GPS, relógio da viagem e executores desligam ao
  fechar a tela; diálogos de retorno conferem se a tela ainda existe.
  Progresso na rota ganhou histerese (não pula em ida/volta nem rua
  paralela), base para a futura voz. Botão Retomar só em viagem;
  toast de posto uma vez por rota/nível, sem repetir a cada km;
  margem da instrução ajusta no PiP.
- **🗺️ Tiles sem travar nem estourar memória.** Cache em memória com
  teto (LRU 120), leitura de disco fora do desenho, download em arquivo
  temporário com rename (tile parcial não conta como baixado),
  offline sem downloads concorrentes, JSON offline escapado e sem
  paradas genéricas, e aviso honesto quando o offline fica incompleto.
- **⛽ Tanque/foto.** Ajustes recarrega os valores salvos ao voltar
  (não reverte nível atualizado no Mapa); a foto do painel agora
  **aparece** no diálogo de confirmação (miniatura da câmera) e
  cancelar a foto no início volta à pergunta do tanque. Continua sem
  leitura automática — nunca afirma o que não leu.
- **🔒 Privacidade.** Backup do app desligado (chave TomTom, favoritos
  e rota não vão para backup; em troca, trocar de aparelho não restaura
  os dados), campo da chave como senha e permissão de rede não usada
  removida. Salvar a rota é atômico e em UTF-8.
- **🔎 Busca enquanto digita** dispara com 3 letras e a base local casa
  prefixo ("planta autom", "pac") sem casar cidade genérica
  ("Horizonte"/"Ceará" continuam sendo a cidade). Manutenção
  transitória: ver o plano TomTom abaixo.

## Plano TomTom (direção do Ronis, ainda NÃO executado)

O Ronis decidiu: **sem mapeamento local de lugares** (a base
`LugaresConhecidos`/PACE não deveria existir), OpenStreetMap considerado
limitado/desatualizado, migração definitiva para **TomTom**, e o usuário
final **não** cria a própria chave. Arquitetura: chave do Ronis num
**proxy backend** (Vercel conectado é o candidato), app chama o proxy,
chave **nunca** embutida no APK nem no GitHub. Nesta versão nada disso
foi executado; a base local e o OSM continuam para não regredir busca,
rota e paradas que hoje funcionam.

Onde cada fonte é usada hoje e o que viraria:

| Uso hoje | Fonte atual | TomTom via proxy |
|---|---|---|
| Busca de endereço/lugar | TomTom com chave do usuário + Nominatim + base local | Search/Places (fuzzy, POI, categoria, typeahead) |
| Rota e alternativas | TomTom (chave do usuário) + OSRM + Valhalla | Routing com traffic, avoid unpaved/toll/ferry |
| Manobras | OSRM steps / TomTom guidance / Valhalla | Guidance do Routing |
| Tiles do mapa | tile.openstreetmap.org + cache/offline | Map Display tiles (política de cache própria) |
| Paradas reais e posto | Overpass + Nominatim | Places/categoria ao longo da rota (along-route) |
| Validação de superfície/areia | Valhalla trace_attributes + Overpass | **Perde-se**: TomTom não expõe superfície trecho a trecho; compensar com avoid=unpavedRoads + seções da rota e aviso honesto |
| Offline | tiles OSM zooms 8–11/13 + rota salva | Rota/paradas salvas continuam; tiles offline dependem da licença TomTom — pode ficar só online com cache |

**Busca esperta, sem tampa-buracos** (direção do Ronis): nada de remendo
caso a caso nem base local. O desenho é principiado: (1) entendimento
genérico da consulta — normalização, siglas/acrônimos, sinônimos de
categoria (planta/fábrica/indústria), parsing de cidade/UF; (2) várias
estratégias em paralelo via proxy (fuzzy, POI, categoria, typeahead)
com fusão, deduplicação e reranqueamento por score, distância,
cobertura de tokens, categoria e similaridade de acrônimo; (3)
resultado incerto marcado "≈ aproximado", nunca afirmado; (4) dado
errado/faltando se corrige **na fonte** (reportar o POI à TomTom), não
compensando no app.

**Teste real já feito com a chave do Ronis** (busca fuzzy perto de
Horizonte): "PACE Horizonte" e "Pace" acham o POI "Pace", Rodovia
BR-116, Horizonte, com score alto. Mas "planta automotiva do Ceará",
"Polo Automotivo do Ceará", "fábrica da Troller Horizonte" e "Produção
Troller" **não** acham — o nome por extenso não é alias na base da
TomTom. A API nova Orbis (`maps/orbis/places/search`) também não acha
"planta automotiva do Ceará", "PAC" também não traz a PACE, e
nearbySearch em 20 km devolve os 100 POIs mais próximos sem a PACE
entrar. Ou seja: busca esperta melhora o geral, mas o alias por extenso
da PACE só se resolve de verdade com correção na base da TomTom ou
similaridade de acrônimo sobre candidatos próximos/categoria
industrial — **validar antes de prometer**. Remover a base local só
depois que a busca via proxy passar nesses casos sem regressão.

## O que mudou na v0.11

**Feedback do Ronis no teste da v0.10:** a parte de colocar o destino
ficou torta, ele não conseguia colocar o destino e só aparecia o
destino, sem o local de partida.

- **📍 Partida e 🏁 Destino visíveis e tocáveis** numa barra reta no
  topo do Mapa. Partida padrão: **Minha posição**. Tocar em qualquer
  campo abre a busca de endereço/lugar; escolher o resultado calcula
  a rota. Se o GPS ainda não localizou, o app espera a posição e
  calcula sozinho quando ela chega.
- **◎** usa a posição atual como partida, **⇅** inverte partida e
  destino (recalculando) e **✕** limpa só o destino, mantendo a
  partida. Botões quadrados e alinhados, nada empilhado torto.
- O resto continua limpo como na v0.10: tempo/distância/chegada,
  instrução só em viagem, Iniciar/Rotas/seguir; Plano dono do
  resumo/paradas e Ajustes só preferências/carro.

## O que mudou na v0.10

**Feedback do Ronis:** informação duplicada entre as abas de rota e a
configuração, e muita coisa sobrepondo o mapa na primeira tela.

- **🗺️ Mapa só para navegar**: destino numa linha, tempo/distância/
  chegada, próxima instrução só em viagem e Iniciar/Rotas/seguir.
  Saíram da primeira tela: linha de origem, chips de favoritos, linha
  do tanque, posto próximo preso, aviso da rota preso e botões de zoom
  (pinça e toque duplo continuam). Posto próximo, quando o tanque pede,
  vira toast passageiro; favoritos continuam na busca; tanque se edita
  nos Ajustes e o app continua perguntando ao iniciar se estiver baixo
  ou desatualizado.
- **🧭 Plano é o dono do resumo**: distância, tempo, chegada, via,
  consumo/autonomia, paradas reais em viagem longa, offline e checagem
  online — num lugar só.
- **⚙️ Ajustes só preferências e carro**: evitar terra/pedágio/balsa,
  vias principais, não recalcular sozinho, favoritos, consumo, tanque,
  nível e foto do painel. Saiu o cartão "Rota atual" e o botão de
  escolher destino (isso é a aba Mapa).
- Nada do que funcionava saiu: rotas alternativas, nunca atalho por
  areia, toasts, PiP em viagem, base local PACE, endereço específico,
  viagem curta útil, offline e não recalcular sozinho.

## O que já vinha da v0.9

**Feedback do Ronis que gerou a v0.9:** a rota da posição atual em
Horizonte até a Produção Troller/PACE (5,8 km) mandava pela estrada de
areia da esquerda, onde ele já quase ficou atolado — *"só passaria com
4x4 maior que ônibus"*. Rota assim é perigosa e inaceitável. Somaram-se:
configurações estilo Waze, rotas alternativas para escolher, toasts
passageiros em vez de alerta preso, visual profissional sem texto
explicativo óbvio, carro genérico (sem "padrão" de modelo), foto do
painel, mapa desatualizado no bairro, TomTom como fonte principal
configurável, respeito ao sentido das vias e janelinha PiP.

- **⚠️ A sinalização da rua vale acima de qualquer instrução.** O app
  respeita o sentido das vias e as restrições da fonte de mapas (TomTom
  quando configurada; senão o mapa aberto) e nunca inventa manobra —
  mas Fortaleza muda: rua de mão dupla vira mão única. Se a placa
  mandar o contrário do app, **obedeça à placa**. Isso aparece na tela
  de escolha de rotas e antes de iniciar rota com risco.
- **🛣️ Nunca atalho por areia.** Cada rota candidata (TomTom, OSRM e
  Valhalla) é validada contra os dados do OpenStreetMap: superfície
  `gravel/dirt/compacted/path/impassable` e uso `track/path` contam como
  terra/areia (com reserva Overpass: `surface=unpaved/sand/dirt/gravel`,
  `highway=track/path`, `tracktype=grade3/4/5`). Com "evitar terra/areia"
  ligado, rota com trecho de areia recebe penalidade pesada e **nunca**
  é a recomendada quando existe pavimentada; se só houver ela, o app
  avisa antes de iniciar e pede decisão.
- **🧭 Rotas alternativas para escolher** (estilo Waze): ao calcular,
  abre a folha de escolha com tempo, distância, chegada, via principal
  e avisos de cada rota — *✅ sem terra/areia*, *⚠️ trecho de
  terra/areia (X km)*, *💰 pedágio*, *⛴️ balsa* ou *superfície não
  verificada* (quando não deu para validar, o app diz isso em vez de
  inventar). A recomendada vem primeiro; o botão **Rotas** reabre a
  escolha.
- **⚙️ Ajustes estilo Waze**: evitar estrada de terra/areia (**ligado
  por padrão**), evitar pedágio, evitar balsa, preferir vias
  principais, não recalcular sozinho. As preferências valem no custo do
  roteador e na ordenação das alternativas.
- **🗺️ TomTom como fonte principal (opcional, gratuita)**: campo
  **Chave TomTom** nos Ajustes. Com a chave, busca e rota vêm da TomTom
  (com alternativas e opções de evitar terra/pedágio/balsa), a base
  local de lugares conhecidos continua por cima e a validação de
  superfície continua valendo. Sem chave — ou se a TomTom não responder
  — o app segue na reserva gratuita (OpenStreetMap/OSRM/Valhalla/
  Nominatim) e avisa por toast, sem travar. Nenhuma chave vai embutida
  e nenhum cartão é exigido pelo app.
  - *Como criar a chave gratuita:* crie conta em
    developer.tomtom.com, crie um app/chave de API no painel e cole a
    chave em **Ajustes → TomTom (opcional)**. O plano gratuito citado
    na decisão é de 50 mil usos/dia sem cartão (confira as condições
    atuais no site da TomTom). Google Maps fica como opção futura.
- **📍 Bairro Buenos Aires II (Horizonte/CE) investigado**: no mapa
  aberto, a posição testada encaixa na Rua Sebastião Sales (67 m da via
  mais próxima); num raio de 700 m há 62 vias, 40 sem nome e 12
  `unpaved`; em 1,5 km, 253 vias, 141 sem nome e só 18 com superfície
  pavimentada registrada. Ou seja: **a base aberta está defasada/
  incompleta ali**. Mitigação: o app encaixa origem/destino na via real
  mais próxima sem inventar rua, avisa *"sua rua não consta no mapa; a
  rota começa na via mais próxima"* quando o encaixe passa de 50 m e
  nunca recomenda `track/path`. Caminho para corrigir de vez: chave
  TomTom (base mais atual) ou contribuir com o OpenStreetMap
  (openstreetmap.org → Editar) desenhando/nomeando as ruas do bairro.
- **🔔 Toasts passageiros**: informação temporária (rota pronta, fonte
  de mapa, offline pronto, tanque atualizado) some sozinha. Preso na
  tela só o essencial para dirigir: instrução de curva, tempo/
  distância/chegada e aviso de segurança da rota escolhida.
- **✨ Visual profissional**: cartões consistentes, botões grandes,
  hierarquia clara, abas Mapa/Plano/Ajustes, sem texto explicativo
  óbvio na tela (explicação mora aqui no README) e sem amarrar o app a
  modelo de carro — consumo e tanque são editáveis para qualquer carro.
- **📷 Foto do painel**: botão na edição do tanque e nos Ajustes abre a
  câmera. **Nesta versão não há leitura automática** — o app não afirma
  leitura que não fez: depois da foto, confirmação rápida
  Cheio/3/4/Metade/1/4/Reserva. Leitura automática do marcador é o
  próximo passo.
- **⧉ PiP (janelinha flutuante)**: durante a viagem, o botão ⧉ segura o
  mapa com a próxima instrução numa janela sobre outros apps
  (Picture-in-Picture do Android).

**Teste real da v0.9** (posição aprox. -4.0984, -38.5147, Buenos Aires
II → PACE -4.080379, -38.499726, replicando candidatas, validação e
pontuação do app):
1. **Recomendada: 14 min · 11,7 km via BR-116/CE-350, 0,00 km de
   terra/areia** (10,4 km de via principal).
2. Alternativa do print: 14 min · 5,8 km via Rua Luis Domingos de
   Sousa, **2,14 km de terra/areia** — detectada, avisada e **não**
   recomendada. É a estrada de areia da esquerda do print; a rota
   recomendada não passa por ela.

## O que já vinha da v0.8
- **🏭 Base local de lugares conhecidos** (`LugaresConhecidos.java`,
  editável: um bloco por lugar, com nome, endereço, coordenadas e
  aliases): lugares do Ceará/Brasil que faltam no mapa aberto ou
  trocaram de nome entram uma vez, com todos os nomes pelos quais as
  pessoas procuram — nome novo, nome antigo e sigla.
- **PACE no topo, sem selo de aproximado**: *"planta automotiva do
  Ceará"*, *"PACE"*, *"pace horizonte"*, *"planta automotiva"*,
  *"polo automotivo do Ceará"* e *"fábrica da Troller"* acham
  **PACE — Planta Automotiva do Ceará · BR-116 · Horizonte/CE ·
  antiga fábrica da Troller** como primeiro resultado, na hora e
  **inclusive offline** (a base vai dentro do app). Testado de verdade
  compilando a base e rodando as buscas; buscar só *"Horizonte"* ou
  *"Ceará"* continua sendo a cidade, não a fábrica.
- **Busca mais esperta no geral**: sigla maiúscula, sem acento, ordem
  das palavras trocada e começo de palavra enquanto digita contam na
  pontuação; resultado aproximado continua marcado com "≈" só quando
  é realmente aproximado.

**Feedback do Ronis que gerou a v0.7:** no print da v0.6 a lista mostrava
*"Parada em Parada sugerida · km 126 — km 126, desvio de 0 km, procurar
posto com banheiro perto daqui (estimado)"* — *"essas sugestões de parada
são deveras ruim"*. Era a rota guardada por versão antiga, com paradas
genéricas, sendo exibida como se fosse parada real. Mais dois retornos:
não usar o endereço do trabalho como exemplo de busca, e a busca não
achou *"planta automotiva do Ceará"*.

## O que já vinha da v0.7
- **🛑 Parada genérica/estimada nunca é exibida**: nem na lista, nem no
  mapa, nem no aviso. Rota longa guardada sem cidade/lugar real tem as
  paradas **recalculadas automaticamente ao abrir** (só as paradas, a
  rota não muda); sem internet, elas ficam escondidas com aviso honesto
  e botão **"Recalcular paradas reais agora"** na aba Plano.
- **Texto limpo**: *"🛑 Canindé, CE · km 253"*, uma vez só, com tempo
  dirigindo, nome do posto/lugar e desvio real (*"desvio de 23 m da
  rota"* ou *"na beira da rota"*). Banheiro só aparece se constar no
  mapa. Sem repetir km, sem "desvio de 0 km".
- **Busca de lugar conhecido melhor**: nome exato que não consta no
  OpenStreetMap não volta só "não achei" — tenta variações (sem acento,
  termos principais, sinônimos planta/fábrica/indústria, com
  cidade/estado, na região da sua posição) e mostra **resultados
  aproximados marcados com "≈ aproximado"**, para conferir antes de ir.
  Testado: *"planta automotiva do Ceará"* não consta com esse nome no
  mapa aberto (volta aproximados em Fortaleza/CE, marcados);
  *"shopping iguatemi bosque"* acha o Iguatemi Bosque; *"fábrica da
  Troller Horizonte"* acha a Produção Troller. Se nada constar, a
  mensagem diz isso e sugere nome antigo/conhecido ou cidade/bairro
  próximo.
- **Exemplo de endereço trocado**: agora é *"Avenida Beira Mar, 1000,
  Fortaleza"* na tela de busca e nas mensagens de erro.
- **Mais resiliência**: espelho da Overpass, segunda passada direcionada
  só nos trechos sem candidato perto da rota e nova tentativa quando o
  serviço aberto oscila.

## O que já vinha da v0.6
- **🏠 Endereço específico como destino (e origem)**: busque rua com
  número, bairro, cidade ou lugar conhecido — ex.: *"Avenida Beira Mar,
  1000, Fortaleza"* ou *"Shopping Iguatemi Bosque, Fortaleza"*. A busca
  combina consulta livre e estruturada do Nominatim/OpenStreetMap e cada
  resultado mostra o **endereço completo** (rua, número · bairro ·
  cidade/UF · CEP) e a **distância da sua posição**. Busca **enquanto
  digita** (com pausa, respeitando o limite do serviço).
- **🧭 Viagem curta útil, sem parada poluindo**: abaixo de ~2h, nada de
  parada sugerida — só rota, tempo, distância, **chegada estimada**,
  instrução com **nome de rua** (*"Vire à direita na Rua X em 300 m"*,
  instruções reais do OSRM), seguir posição, velocidade e aviso de
  chegada. Paradas reais a cada ~2h **só entram em viagem longa**.
  Testado: Horizonte → Pacajus, 12,3 km em ~15 min, navegação direta.
- **⛽ Tanque inteligente, sem poluir a tela**: uma linha tocável no
  cartão inferior — *"⛽ Tanque 75% · autonomia ~396 km · atualizado
  hoje"*. Toque para editar o nível rápido (Cheio, 3/4, Metade, 1/4,
  Reserva). Se o nível estiver **desatualizado (mais de 3 dias ou nunca
  informado)** ou baixo para a rota, ao iniciar o app pergunta
  **"Como está o tanque?"** antes de sair.
- **⛽ Posto próximo quando precisa**: com tanque baixo (≤1/4 ou
  autonomia menor que a rota + reserva) ou nível desatualizado, aparece
  uma linha com o **posto mapeado mais útil perto da rota**:
  *"Posto próximo: Shell (Pacajus) a 2,3 km daqui · km 8 da rota, na
  beira da estrada"*. Se não houver posto mapeado perto, o app diz isso
  honestamente. Com tanque folgado e atualizado, nada aparece.
- **⭐ Favoritos e recentes, um toque**: defina **Casa** e **Trabalho**
  na tela Carro; eles viram botões na busca e chips na tela do mapa —
  um toque e a rota calcula da sua posição. Os **5 destinos recentes**
  também ficam na busca para ir de novo com um toque.
- **Menos travado no uso diário**: se você iniciar longe da origem
  guardada, o app **pergunta** se quer recalcular da sua posição (nunca
  recalcula sozinho); aba "Paradas" virou **"Plano"** (viagem curta não
  é só parada); linha da rota mais fina em trajeto curto, rua a rua.

## O que já vinha
- **v0.5 — paradas reais sobre a rota, com nome da cidade**: em viagem
  longa, cada pausa de ~2h procura posto/restaurante/cidade reais no
  OpenStreetMap perto da linha da rota (Overpass; reserva Nominatim),
  marcador no lugar com linha até a rota, cidade/km/desvio na lista.
  Banheiro só é afirmado se constar no mapa. Teste real Novo Oriente →
  Horizonte: Pedra Branca km 129, Canindé km 253, Pacatuba km 391.
- **v0.4 — seleção de destino e rota real** (OSRM), tela principal limpa
  (mapa em tela cheia, barra de destino, cartão compacto), controles
  grandes: inverter, limpar, rota toda/seguir, zoom, centralizar.
  Rota guardada no celular; sem internet, mensagem clara e nada apaga.

## As telas
- **🗺️ Mapa** — tela cheia, zoom de rua seguindo o GPS, seta no rumo,
  barra reta de Partida/Destino no topo, instrução com rua só em
  viagem ativa e tempo/distância/chegada.
- **🧭 Plano** — resumo (distância, tempo, chegada estimada, litros,
  autonomia, bom momento de abastecer); em viagem longa, paradas reais
  a cada ~2h; em viagem curta, aviso de navegação direta. Baixar
  rota/mapa offline e checagem online (pergunta antes de desviar).
- **⚙️ Ajustes** — preferências de rota, favoritos casa/trabalho,
  consumo e tanque editáveis para qualquer carro, nível com data de
  atualização e foto do painel. Sem resumo da rota.

## Como instalar no Motorola
1. Baixe `ParadaCerta-v12.apk`. Instala por cima da v0.11.
2. Toque no arquivo; se o Android avisar fonte desconhecida:
   **Configurações → Permitir desta fonte** e volte. Toque em **Instalar**.
3. Aceite a localização. Toque em **Destino** e busque um
   endereço perto, ex.: um lugar a ~11 km. A rota aparece com tempo,
   distância e chegada estimada, **sem parada sugerida**.
4. Nos **Ajustes**, defina Casa, Trabalho e o nível do tanque; com
   nível baixo ou desatualizado, o app pergunta ao iniciar e avisa o
   posto próximo por toast.
5. **Importante:** rota longa guardada por versão antiga, com parada
   genérica, tem as paradas reais recalculadas sozinha ao abrir com
   internet — confira na aba **Plano**. Sem internet, toque em
   **"Recalcular paradas reais agora"** quando houver sinal.

## Limitações honestas
- **Endereço e lugar dependem do que está mapeado**: número de casa nem
  sempre existe no OpenStreetMap, e lugar conhecido pode não constar
  com o nome que você conhece; a busca mostra aproximados marcados com
  "≈", sem inventar que é o lugar. A base local cobre os lugares já
  cadastrados nela (começando pela PACE) e cresce um bloco por lugar —
  achou outro que o Waze acha e o ParadaCerta não, é só avisar que entra.
- **Instrução de rua é a do OSRM público**, sem voz ainda e sem trânsito
  em tempo real — o Waze ainda ganha em trânsito; o ParadaCerta ganha em
  não recalcular sozinho, parada planejada e tanque. Voz é próximo passo.
- **Posto próximo** é o mapeado mais útil perto da rota; posto fechado
  ou sem nome no mapa pode aparecer/ficar de fora. Confira ao chegar.
- **Buscar, calcular rota, paradas e posto precisam de internet**
  (Nominatim/OSRM/Overpass públicos, sem chave, que às vezes oscilam ou
  limitam — o app tenta de novo e avisa honestamente); depois rota,
  manobras e paradas ficam salvas offline. Tiles carregam online e ficam em
  cache; download offline cobre a visão geral (zooms 8–11, até 13 em
  rota curta). Busca limitada ao Brasil.
- Checagem de problemas na rota ainda é simulada; a regra "perguntar
  antes de desviar" já está na interface.
- Não testado em aparelho pela equipe de build; o teste real é o Ronis
  no Motorola, inclusive destino perto e tanque baixo.

## Android Auto (espelhamento na tela do carro) — caminho preparado
Pedido do Ronis em 22/12/2026, só Android. **Ainda não ativo**: exige
migrar o build manual para Gradle/Android Studio, usar `androidx.car.app`
(`CarAppService` + templates), declarar
`com.google.android.gms.car.application` no manifesto e testar no
Desktop Head Unit.

## Código e build
- Fonte em `../app/src/main/java/br/ronis/paradacerta/`:
  `MainActivity.java` (mapa, tanque, posto, favoritos),
  `BuscaActivity.java` (endereço, recentes, favoritos),
  `ParadasActivity.java` (plano/resumo/paradas), `CarroActivity.java` (ajustes/carro/favoritos),
  `MapaView.java` (mapa OSM próprio, instrução com rua),
  `Plano.java` (rota/manobras/paradas, tanque, recentes),
  `Rede.java` (Nominatim endereço, OSRM steps, paradas e posto),
  `LugaresConhecidos.java` (base local editável de lugares/aliases),
  `Ui.java`, `MapaOffline.java`, `RotaData.java`.
- Sem biblioteca externa; tiles/busca/paradas/posto do OpenStreetMap
  (Nominatim/Overpass), rota do OSRM público, atribuição © OpenStreetMap.
- Build manual sem Gradle: `../app/build.sh` (aapt2 + javac + d8 +
  zipalign + apksigner), JDK 17 e Android SDK 34 em `../tools/`.
- Pacote `br.ronis.paradacerta`, versão 0.12 (versionCode 12),
  minSdk 26, targetSdk 34. Permissões: internet e localização.
