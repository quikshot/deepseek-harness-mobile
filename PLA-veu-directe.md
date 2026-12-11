# Veu en directe: pla i anàlisi (web primer)

Data: 2026-12-11 · Branca `i18n/ca` · Aquest document **no executa res**: és un pla.

Requisit previ: [`ESTUDI-veu-streaming.md`](ESTUDI-veu-streaming.md), que ja porta la part
de models, mesures i referències. Aquí no la repeteixo; hi faig referències creuades per
seccions (A, B i C).

Les referències a DSH són a la còpia de treball
`/home/quikshot/projectes/dsh-no-telemetry/dsh-0.2.2-rc.5/`, i les del perfil viu, a
`~/.dsh/profiles/web/`. Totes s'han comprovat llegint el codi d'avui, no de memòria.

---

## 0. Les quatre preguntes

1. Com fem streaming, de veritat, en comptes d'esperar un fitxer sencer?
2. El límit de temps de dos minuts hi ha de ser, o es pot fer més gran?
3. Com funciona el streaming, explicat d'una manera senzilla?
4. Es pot fer un mode de veu com el del ChatGPT — jo parlo i l'aplicació contesta — amb un
   plugin de DSH, i és més fàcil començar per la web?

---

## 1. L'estat d'avui, comprovat fitxer per fitxer

| Fet | On | Què implica per al pla |
|---|---|---|
| El micròfon **ja és a la web** i ja fa servir el teu servidor Whisper | `~/.dsh/profiles/web/cordis.patch.yml` (files `speech-to-text`, `api-speech-to-text`, `ui-voice-input`, `speech-to-text-whisper`) | No hem de descobrir la web de zero: ja hi ha un botó, ja transcriu en català i ja se'n pot canviar el comportament amb una fila del perfil |
| El reconeixedor del perfil és el teu paquet local | `~/projectes/varis/dsh-whisper-speech/index.js:26-34` (crida a `POST {baseUrl}/audio/transcriptions`, model `whisper-large-v3-turbo`) | El que fem amb el reconeixedor ho podem fer nosaltres, sense esperar res de DSH |
| L'idioma que accepta el teu proveïdor | `index.js:29`: `auto, ca, es, en, fr, it, pt, de` | Per això el dictat del mòbil funciona ara: demana `ca` i el catàleg el confirma. El proveïdor oficial (`speech-to-text-sensevoice/src/input.ts:5`) només declara `auto, zh, en, yue, ja, ko`, i **no** hi és el català |
| El contracte de reconeixement és **d'un fitxer sencer** | `packages/experimental/speech-to-text/src/types.ts:115-124` (un proveïdor només sap reconèixer «una gravació completa») | No hi ha res de flux dins del contracte. Cap dels clients pot enviar trossos avui, i cap no en pot rebre de parcials |
| La web captura per lots | `client-ui-voice-input/src/client/audio.ts:63` (`getUserMedia`), `:152` (`OfflineAudioContext(…, 16000)`), `:13` (`encodeWave`), `:34` (`audioBase64`); `VoiceInput.tsx:115-118` (`stop()` i després `transcribe`) | Grava, en descodifica el so, el torna a mostrejar a 16 kHz, en fa un WAV, el passa a base64 i l'envia. No hi ha detecció de silenci ni fragments |
| El mòbil fa exactament el mateix viatge | `app/src/main/java/com/labteto/dshmobile/ui/voice/` (`PcmCapture.kt`, `PcmWav.kt`, `HarnessSpeechEngine.kt`) | El que canviï a la web es pot portar al mòbil amb el mateix esquema |
| Els límits són configurables, i els publica el catàleg | `api-speech-to-text/src/index.ts:31-32` (`maxAudioBytes` 4 MiB, `maxDurationSeconds` 120 s), `:45` (`catalog()`), `:92-99` (comprovacions) | El mòbil no té un límit propi: el llegeix del catàleg (`SpeechLimits.kt#L46` `speechLimitsOf`) i retalla la gravació segons el que digui l'amfitrió |
| El teu proveïdor té un termini propi | `dsh-whisper-speech/index.js:15` (`timeoutMs`, per defecte 60.000 ms, màxim 600.000) | Pujar la durada sense pujar aquest número fa que la gravació llarga es talli per termini, no per límit de mida |
| El RPC ja té un canal de flux, i és bidireccional | `packages/api/gateway/src/stream-protocol.ts:6-7` (`/api/remote.mux`), `docs/api-gateway.md:60` (un mètode `@Remote({mode:'stream'})` dona `RemoteStream<Out, In>` i l'amfitrió llegeix el que puja amb `ctx.invocation.uplink<In>()`) | Enviar àudio a mesura que es parla **no** requereix inventar un transport. Dos matisos: la cua amunt té un sostre de 256 KiB (`streamInboxBytes`, `api-gateway/src/stream-server.ts:389-390`, error `gateway/uplink-overflow`) i el mòbil ja té client de mux (`RemoteStreamMux.kt`) però **no** l'ha fet servir mai per a veu |
| La ruta `speech` és exactament això i res més | `api-speech-to-text/src/index.ts:43-110`: `catalog`, `follow`, `configure`, `prepare`, `cancelPreparation`, `transcribe` | Qualsevol peça nova (sessió de fragments, síntesi) ha de ser un espai de noms propi, i les regles d'accés van per `<espai>/<mètode>` (`liveshare/src/endpoint-classification.ts:175`, on `speech/transcribe` és `owner-only`) |
| El sostre de transport és molt més alt que el de veu | `packages/client/connection/src/http-bridge.ts:15` (`DEFAULT_MAX_REQUEST_BODY_BYTES = 300 MiB`, configurable a la fila `@deepseek-ai/dsh-client-connection`) | El coll d'ampolla no és la xarxa ni el servidor: són els dos números de la secció 3 i el termini que s'imposa a si mateix cada client |
| A DSH **no hi ha síntesi de veu** | `grep -rli "text-to-speech\|\btts\b" packages` no dona res | El mode assistent necessita una peça nova, i és la que no existeix en cap lloc del derivat |

La conclusió de tot plegat: **avui, a la ruta de veu, només hi ha un camí, i és de lots**. El
transport sí que sap fer flux, però ningú no el fa servir per a l'àudio. El streaming no és un
interruptor: és afegir, una per una, les capacitats que falten, i cada capacitat té un lloc
diferent.

---

## 2. El streaming, explicat senzill

### 2.1 Lot i flux, amb un exemple de dos minuts

- **Lot** (com funciona ara): pares de parlar, esperes dos segons de silenci, el mòbil tanca el
  fitxer, l'envia sencer, el servidor hi treballa del primer segon a l'últim i et torna el text.
  Tot el temps de resposta és el temps d'inferència d'una gravació que ja fa estona que has fet.
- **Flux**: vas enviant el que has sentit mentre passa, i el text va apareixent mentre encara
  parles. Quan pares, gairebé tot ja està escrit; només falta polir l'últim tros.

La diferència no és de velocitat del servidor: és que el lot fa **una** feina al final, i el flux
en fa **moltes de petites** mentre tu parles. Per això el flux gasta més recursos i respon abans.

### 2.2 Són tres corrents diferents, i no s'han de confondre

| Corrent | Què mou | Estat avui |
|---|---|---|
| Àudio cap amunt | trossos de 16 kHz mentre parles | inexistent: un sol enviament |
| Text parcial cap avall | «el que ja sé» mentre es reconeix | inexistent a DSH; el mòbil ja té el receptacle (`DictationText.kt#L106` `mergePartial`) |
| Resposta de l'agent | tokens de la resposta, a mesura que es generen | **ja és de flux**: el que falta és llegir-la en veu i frase a frase |

El que deies — «transcriure de pressa perquè els tokens es vagin enviant» — són dos d'aquests
corrents: el segon i el tercer. El tercer ja funciona; el segon és la feina grossa.

### 2.3 Per què Whisper no pot ser de flux, i què fem llavors

Whisper mira finestres de 30 s i genera el text d'una tacada: no pot emetre una paraula abans
d'haver mirat el tros sencer (ho detalla l'estudi, secció 1.3). Per això, contra un endpoint
com el teu, el streaming es fa **simulant-lo al client**: finestres curtes i encavalcades, un prefix
que ja donem per bo i una cua que es torna a calcular (estudi, secció 2.1 i opció A). No és el
reconeixedor de flux; és el mateix reconeixedor, preguntat moltes vegades.

Si volem un reconeixedor que de veritat reconegui de flux, cal un altre model
(estudi, secció 3: `sherpa-onnx`, Vosk amb català verificat, Moonshine només anglès).

---

## 3. El límit de dos minuts: és obligatori?

**No és un límit del protocol ni de la xarxa: és una configuració amb valor per defecte.**

- `maxDurationSeconds: 120` i `maxAudioBytes: 4 MiB` són els valors per defecte de la configuració
  del plugin `api-speech-to-text` (`api-speech-to-text/src/index.ts:31-32`). Ningú no els imposa:
  els declara el paquet, i una fila del perfil els canvia.
- A 16 kHz, un sol canal i 16 bits: 4 MiB fan uns 131 s, així que el que talla primer és la durada.
- El mòbil **no** imposa res: pregunta el catàleg i retalla la gravació al que digui l'amfitrió
  (`SpeechLimits.kt#L46`, `#L27`). Si puges el límit a l'amfitrió, el mòbil el segueix sense
  actualitzar-se.

### Els tres sostres que hi ha, i qui mana a cadascun

| Sostre | Valor d'avui | Es pot pujar? |
|---|---|---|
| La configuració de la ruta de veu | 120 s i 4 MiB (`api-speech-to-text/src/index.ts:31-32`) | sí, és una fila del perfil |
| El transport HTTP | 300 MiB (`http-bridge.ts:15`, clau `maxRequestBodyBytes` de la fila `@deepseek-ai/dsh-client-connection`) | sí, i no cal |
| Els terminis que s'imposa cada client | la web s'atura sola al valor del catàleg (`VoiceInput.tsx:147`); el mòbil retalla la gravació al que diu el catàleg però **es rendeix al cap de 60 s** d'espera (`HarnessSpeechEngine.kt#L153` `finishDeadlineMs`); el proveïdor se'n dona un a si mateix (el teu: 60 s per defecte, fins a 600 s; el que porta DSH: 120 s, `speech-to-text-sensevoice/src/recognizer.ts:290`) | el del navegador i el del servidor, sí; el del mòbil demana una compilació nova |

Per això mateix, pujar la durada a l'amfitrió **no és suficient** si es volen gravacions de cinc
minuts des del telèfon: el telèfon deixarà d'esperar abans que el servidor hagi acabat.

Un altre detall que afectarà el dictat per finestres: el servidor accepta un únic WAV canònic —
44 bytes de capçal, PCM de 16 bits, un sol canal i 16.000 Hz, sense cap tros addicional
(`speech-to-text/src/wave.ts:9-34`). Cada finestra haurà de ser un WAV sencer per si mateixa, cosa
que `PcmWav.encode` (`PcmWav.kt#L37`) ja fa exactament.

### Com es puja, concretament

Al mateix lloc on ja tens el teu Whisper (`~/.dsh/profiles/web/cordis.patch.yml`):

```yaml
- id: api-speech-to-text
  name: '@deepseek-ai/dsh-experimental-api-speech-to-text'
  config:
    maxDurationSeconds: 300     # per defecte: 120
    maxAudioBytes: 10485760     # per defecte: 4 MiB; a 16 kHz, 10 MiB fan ~327 s
- id: speech-to-text-whisper
  name: 'dsh-whisper-speech'
  config:
    baseUrl: http://192.168.122.94:8081/v1
    model: whisper-large-v3-turbo
    timeoutMs: 240000           # per defecte: 60.000; si no el puges, la gravació llarga mor aquí
```

### El que costa pujar-lo

| Cost | xifra |
|---|---|
| Mida del missatge | el base64 fa un 33 % més gran el WAV: 300 s = 9,6 MB → uns 12,8 MB de JSON per una sola crida |
| Temps d'inferència | creix amb la durada; per a uns quants minuts pot passar del termini de 60 s |
| Risc | un error al final perd **tota** la gravació, i el dictat llarg és on més errors hi ha |

### Recomanació

- Per a ús puntual, **300 s és raonable** des del navegador, amb el `timeoutMs` pujat. Des del
  telèfon, 300 s encara xoca amb els 60 s d'espera de l'aplicació: fins que no surti una compilació
  amb un termini d'espera més llarg a `finishDeadlineMs`, al mòbil val més deixar la gravació per sota del minut.
- Per a ús còmode, el límit no és el problema: el problema és que l'usuari no sap quan acabarà.
  El dictat incremental (secció 4, fase 1) fa que el límit **deixi de ser el coll d'ampolla**,
  perquè cada gravació ja no és un fitxer gegant: són trossos petits, i el text no es perd mai.

---

## 4. El pla, per fases

Esforços marcats (est.) com a sessions de treball d'unes quatre hores, amb proves.

### Fase 0 — Que el que ja funciona funcioni bé *(feta)*

- Tallar la gravació pel silenci de la mateixa gravació, no pel seu pic
  (`HarnessSpeechEngine.kt`, `SILENCE_LEVEL` / `SPEECH_RISE` / `SPEECH_HANG` / `SILENCE_MILLIS`).
- Demanar l'idioma que el catàleg confirma i mai una cadena buida (`SpeechLimits.kt`).
- Distingir una còpia de proves per la versió que es llegeix a l'aplicació.

### Fase 1 — Dictat incremental a la web *(opció A; cap canvi a DSH)*

- **Què**: mentre es fa clic i es parla, cada 1,5-2 s s'envia la finestra corrent al mateix
  `speech/transcribe`; el text que es mostra és un prefix que ja no es toca i una cua que es
  reescriu. Quan l'usuari acaba, una última finestra tanca la frase.
- **On**: un fork local de `client-ui-voice-input` (o un plugin propi amb el seu propi botó, com
  el teu `dsh-whisper-speech` fa amb el perfil). El que canvia: `audio.ts` deixa de ser
  «gravar i prou» i exposa `slice(seconds)`, i `VoiceInput.tsx` passa de `stop()` a un bucle de
  finestres amb una sola petició en vol (cal cancel·lar l'anterior, si no s'acumulen).
- **Cal tocar DSH?**: no. La cua de la web ja accepta la crida; no canvia el contracte.
- **Esforç (est.)**: 2 sessions.
- **Risc principal**: les finestres curtes transcriuen pitjor. Cal mesurar-hi l'encavalcament
  (estudi, secció 2.3) i quedar-se amb el prefix que no canvia.
- **Quan sabrem que va bé**: primer text visible menys d'1,5 s després de la primera paraula; cap
  paràgraf escrit no es pot esborrar tot sol; una gravació de 5 minuts no perd res.

### Fase 2 — El mateix al mòbil

- **Què**: el `PcmCapture` ja dona blocs de 100 ms; cada finestra és un WAV curt amb la cua
  encavalcada, i el resultat es fusiona amb `mergePartial` (`DictationText.kt#L106`), que ja existeix
  i ja té proves.
- **On**: `HarnessSpeechEngine.kt` (finestres en lloc d'un sol `end()`), `DictationController.kt`
  (ja té el circuit parcial → final, `#L297` i `#L316`).
- **Cal tocar DSH?**: no.
- **Esforç (est.)**: 2 sessions; el camí i les proves ja els fa la fase 1.
- **Risc principal**: bateria i xarxa mòbil (més crides); cal límit de cua i cancel·lació.
- **Quan sabrem que va bé**: text que va apareixent mentre es parla, i el que ja era escrit no
  canvia de lloc; el consum de bateria d'un dictat d'un minut, mesurat, no gaire més del d'ara.

### Fase 3 — Reconeixement de flux de veritat, al harness *(opció B)*

- **Què**: una **sessió de reconeixement** oberta al harness, per un sol canal: l'àudio puja a
  mesura que es parla i els parcials baixen a mesura que es reconeixen. Això ja ho permet el
  transport: un mètode `@Remote({mode:'stream'})` és un canal amb amunt i avall
  (`RemoteStream<Out, In>`, `docs/api-gateway.md:60`) que viatja per `/api/remote.mux`. Cal preveure
  el sostre de la cua amunt (`streamInboxBytes`, 256 KiB per defecte) o controlar el ritme d'enviament.
  Això **no** toca el contracte `SpeechProvider`: és un espai de noms propi del nostre paquet.
- **On**: un paquet nou al perfil (o una extensió del teu `dsh-whisper-speech`) amb un reconeixedor
  de flux: `sherpa-onnx` (estudi, secció 3.2) o Vosk amb català verificat (secció 3.3).
- **Dues maneres de fer el canal, i triar bé estalvia dies**:
  1. **Mètode remot propi**: cal que el paquet generi ell mateix els fitxers
      (`lib/typert.host.*` i `lib/typert.remote-client.*`), perquè el generador només funciona dins
      del monorepo de DSH (`scripts/generate-typert.ts:1-30`). El paquet de veu oficial és la plantilla.
  2. **Ruta o canal propi**: un plugin pot registrar una ruta HTTP (`ctx.webServer.register`,
      exemple real a `experimental/webhook-github/src/index.ts`) o una millora de WebSocket
      (`registerUpgrade`, exemple a `experimental/inspector/src/host/plugin.ts:130`), i el navegador
      hi obre un `WebSocket` normal. El contracte en surt més fluix, però muntar-ho costa molt menys.
  Recomanació: començar per la 2 per provar la idea, i passar a la 1 quan sigui clar que va.
- **Cal tocar DSH?**: no per començar. Si algun dia volem que els fragments entrin dins de
  `speech/transcribe`, això és un canvi upstream al contracte (`types.ts:115-124`).
- **Esforç (est.)**: 4 sessions (descàrrega i proves del model incloses).
- **Risc principal**: la qualitat en català del model de flux. Es mesura abans de res.
- **Quan sabrem que va bé**: parcials amb menys de 300 ms de retard sobre la veu i qualitat no
  pitjor que la finestra de Whisper d'avui.

### Fase 4 — Mode assistent: parlo i l'aplicació contesta *(opció C)*

- **Què**: la conversa sencera, en un panell de la web.
  1. Micròfon amb cancel·lació d'eco: la web ja demana `echoCancellation` i `noiseSuppression`
     (`audio.ts:63`), així que parlar mentre l'aplicació parla no és un problema sense resoldre.
  2. Detecció de final de torn: el VAD (el mateix criteri de la fase 0, o el Silero VAD que el
     harness ja sap baixar).
  3. Torn a l'agent: el text tancat s'envia a la sessió; la resposta ja arriba token a token.
  4. **Síntesi de veu frase a frase**: la peça que falta. Un servei `speech/synthesize` amb dos
     proveïdors: un de local (Piper, que té veus en català) i un de compatible amb OpenAI
     (`/v1/audio/speech`) si en vols un de comercial. Cada frase acabada de generar se sintetitza
     i es reprodueix mentre l'agent encara escriu la següent (superposicions de l'estudi,
     secció 4.2).
  5. Interrupció: si tornes a parlar, la reproducció es talla i el torn passa a ser teu.
- **On**: un **bundle** de DSH (paquet + `cordis.patch.yml`, amb el mateix esquelet que el teu
  `dsh-whisper-speech`): part d'amfitrió (sessió i síntesi) i part d'interfície (panell de
  conversa). La interfície no s'ha d'inventar l'enganxament: el botó del micròfon ja s'encaixa en un
  espai declarat (`client-ui-voice-input/src/client/mount.ts:54-60`, espai `conversation.input.activity`),
  i un altre espai del mateix tipus serveix per al panell de la conversa.
- **Dues coses que avui no existeixen en cap lloc i que cal crear**: sortir so (no hi ha cap camí de
  reproducció a DSH: ni síntesi, ni cap adjunt d'àudio — els adjunts són imatge i fitxer,
  `attachment/src/types.ts:115-133`) i, si volem que l'agent decideixi quan escoltar, una eina
  d'entrada de veu, perquè ara no n'hi ha cap (`ctx.tools.register` és el lloc on es declaren).
- **Cal tocar DSH?**: no per al paquet propi; queda per decidir si ho puges a DSH o ho deixes com a
  paquet teu. Crec que el camí honest és paquet teu primer, i pujar-ho després que funcioni.
- **Esforç (est.)**: 3 sessions per tenir una conversa usable (amb síntesi compatible OpenAI) i
  2 més si volem veu local en català.
- **Risc principal**: la veu sintetitzada en català de qualitat. És una decisió de llista de la
  compra, no tècnica.
- **Quan sabrem que va bé**: temps entre «deixo de parlar» i «comença a sonar la resposta»,
  mesurat, per sota d'1,5 s; i que em talli parlant aturi la veu en menys de 200 ms.

### Fase 5 — El mode assistent al mòbil

- **Què**: mateixa conversa, amb reproducció d'àudio i captura en mode comunicació
  (`VOICE_COMMUNICATION`, que activa l'eco del telèfon).
- **Esforç (est.)**: 3 sessions.
- **Risc principal**: l'eco del telèfon (parlar mentre sona) és més difícil que al navegador.
- **Quan sabrem que va bé**: una conversa de cinc torns sense prémer res, i sense que la veu de
  l'aplicació s'escolti a si mateixa i talli la resposta.

---

## 5. On viu cada peça (i què no pot ser un plugin)

| Peça | Pot ser un paquet nostre? | Nota |
|---|---|---|
| Botó de micròfon i dictat incremental a la web | sí | un fork o un plugin amb el seu propi botó |
| Reconeixedor (Whisper, sherpa, Vosk) | sí | ja ho fas amb `dsh-whisper-speech` |
| Sessió de fragments i parcials | sí, com a servei propi | per un espai de noms propi, o amb una ruta i un canal propis; no entra a `speech/transcribe` |
| Síntesi de veu | sí | no hi ha res a DSH que calgui trencar |
| Mode assistent sencer | sí, com a bundle | interfície + servei + configuració |
| Posar fragments dins del contracte `SpeechProvider` | no | és un canvi upstream de DSH (`types.ts:115-124`) |

Per tant, la resposta a la teva intuïció és **sí**: es pot fer com a plugin/bundle de DSH, i
començar per la web és el camí curt, perquè la web ja té micròfon, ja té el botó, ja transcriu en
català amb el teu servidor, ja té cancel·lació d'eco i l'altaveu del navegador hi és de sèrie. El
mòbil és una traducció posterior del mateix pla, no un projecte a part.

---

## 6. El que encara no sabem i com ho comprovem en una tarda

1. **Què fa el teu servidor Whisper** amb peticions curtes i repetides: latència per a 2 s, 5 s i
   10 s; si accepta `stream: true` o `response_format: verbose_json` (estudi, secció 1.2, i la
   seva llista de què mesurar, secció «Què mesurar abans de decidir»).
2. **Quin model de flux aguanta el català** (estudi, secció 3.6). Si cap model no l'aguanta, la
   fase 3 es queda en una fase 1 amb finestres i prou, i no passa res: la fase 4 funciona
   igualment.
3. **Quina veu sintetitzada en català** volem: Piper local o un servei comercial.
4. **On viu la conversa de veu**: al navegador o al harness. Si vols que el mòbil la faci servir
   més endavant, viu al harness.

---

## 7. Tres decisions que són teves, abans de res

1. **Fins on arribar**: dictat que escriu mentre parles (fase 1-2) o conversa completa (fase 4-5).
   La diferència d'esforç és d'unes 5 sessions, i la diferència de risc és la veu sintetitzada.
2. **Pujar el límit de 120 s ara** (quatre línies del perfil, documentat a la secció 3) o esperar
   al dictat incremental, que fa que el límit deixi de ser molèstia.
3. **On ho publiquem**: paquet nostre al perfil (un matí, reversible) o canvis a DSH (més lent,
   queda per a tothom). Recomanació: paquet nostre primer, i ho pugem quan funcioni.

## 8. Ordre recomanat

```
fase 1 (web, dictat incremental)  →  fase 2 (mateix al mòbil)
                                  ↘  fase 3 (flux real, opcional)
                                     → fase 4 (conversa a la web)
                                        → fase 5 (conversa al mòbil)
```

Total estimat del camí complet: **unes 14 sessions (est.)**, amb la fase 1 sola ja canviant
com s'escriu amb veu. Començar per la web no és una preferència estètica: és l'únic lloc on avui
ja hi ha micròfon, català i altaveu, i per tant l'únic on es pot provar res en un dia.
