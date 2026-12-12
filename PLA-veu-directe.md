# Veu en directe: pla i anàlisi (web primer)

Data: 2026-12-11, revisat el 2026-12-12 després de mesurar · Branca `i18n/ca` · Aquest document
**no executa el pla**: és un pla. El que ja ha canviat són els números del sostre de durada del
perfil (secció 3) i les mesures de la secció 4, preses contra els teus servidors.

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
5. Quants de temps hi ha entre deixar de parlar i veure el text, i entre deixar de parlar i sentir
   la resposta, i a cada tros què s'hi pot fer? (secció 4, amb els dos diagrames de seqüència)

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

### Com es puja, concretament — ja ho hem pujat (2026-12-12)

Les files de veu no eren al perfil: les insereix el teu paquet
(`~/projectes/varis/dsh-whisper-speech/cordis.patch.yml`, que posa `speech-to-text` amb
`defaultProvider: whisper-local` i `language: ca`, `api-speech-to-text`, `ui-voice-input` i
`speech-to-text-whisper`). La capa del perfil va després de totes les altres, així que un
per-a-sobre amb el mateix `id` en canvia la configuració sense tocar el paquet. Això és el que hem
afegit al final de `~/.dsh/profiles/web/cordis.patch.yml`, amb una còpia de seguretat del fitxer a
banda (`cordis.patch.yml.bak-20261212`):

```yaml
- id: api-speech-to-text
  config:
    maxDurationSeconds: 300     # per defecte: 120
    maxAudioBytes: 10485760     # per defecte: 4 MiB; a 16 kHz, 10 MiB fan ~327 s
- id: speech-to-text-whisper
  config:
    timeoutMs: 240000           # per defecte: 60.000; si no el puges, la gravació llarga mor aquí
```

Falta **reiniciar** `dsh web` perquè agafi la configuració nova; mentre el servidor no es reiniciï,
el catàleg seguirà dient 120 s i el telèfon continuarà retallant-hi la gravació.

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
  El dictat incremental (secció 6, fase 1) fa que el límit **deixi de ser el coll d'ampolla**,
  perquè cada gravació ja no és un fitxer gegant: són trossos petits, i el text no es perd mai.

---

## 4. Els temps d'un torn, mesurats

Tot el que diu «mesurat» s'ha mesurat avui, 2026-12-12, a la xarxa local, contra els teus
servidors: Whisper a `:8081` i Matxa a `:8082`. Són mesures reals, no suposicions.

### 4.1 Cada peça amb el rellotge

| Peça | Temps d'avui | Com s'ha sabut | Es pot retallar? |
|---|---|---|---|
| Saber que has acabat de parlar | 2,5 s al mòbil; a la web prems «Atura» quan vols | `SILENCE_MILLIS` (`HarnessSpeechEngine.kt#L483`) | **sí**: 0,8-1,0 s; l'arrelament del silenci ja el porta l'app |
| Posar-ho en WAV i pujar-lo (8 s: 256 KB; base64: 341 KB) | 0,01-0,03 s a la xarxa local | càlcul sobre `PcmWav` i `http-bridge.ts:15` | no val la pena tocar-ho |
| Transcripció | 0,66 s (2 s d'àudio) · 0,85 s (10 s) · 1,03 s (20 s) · 1,29 s (30 s) | mesurat contra `:8081` | ja és de pressa: uns 0,5 s constants i 25 ms per segon d'àudio |
| Text visible a la pantalla | després de la transcripció, i prou | avui no n'hi ha abans | **aquí és on es guanya més** |
| LLM: primer token | no mesurat net: una petició de 24-64 tokens hi ha trigat entre 6 i 11 s amb la càrrega al damunt (aquesta conversa també hi corre) | tocat a `:8001` i `:8000` | pendent: mesurar-lo amb la màquina parada |
| LLM: primera frase completa (unes 12 paraules) | no mesurat | — | pendent |
| Sintetitzar la veu | 0,59 s per 1,35 s d'àudio · 2,86 s per 10,6 s · 5,58 s per 19,5 s | mesurat contra `:8082` | **sí**: frase a frase, mai tot el text de cop |
| Arrencar la reproducció | uns 0,05 s al navegador | reproducció normal d'un WAV | és menys que el marge de mesura |

### 4.2 Diagrama de seqüència: el que passa avui

```mermaid
sequenceDiagram
    autonumber
    participant T as Tu
    participant C as Client (app o web)
    participant A as Whisper :8081
    participant L as LLM :8000
    participant V as Matxa :8082
    T->>C: 8 s de veu
    Note over C: 2,5 s — decidir que has parat (SILENCE_MILLIS)
    C->>A: WAV de 8 s en base64 (pujada: 0,02 s)
    A-->>C: text (0,85 s)
    Note over C: primer text visible: +3,4 s
    C->>L: el text, al torn de l'agent
    L-->>C: primera frase de la resposta (primer token + la frase)
    C->>V: el text de la primera frase
    V-->>C: WAV de la frase (~1 s)
    C-->>T: se sent la primera paraula: ~8 s després de parar
```

### 4.3 Diagrama de seqüència: amb preprocessament, que és el que vols

```mermaid
sequenceDiagram
    autonumber
    participant T as Tu
    participant C as Client
    participant A as Whisper :8081
    participant G as Agent de DSH
    participant V as Matxa :8082
    T->>C: vas parlant
    loop cada 1,5-2 s, mentre encara parles
        C->>A: finestra de 2-4 s
        A-->>C: prefix estable + cua per refer
        C->>G: (provat) el prefix ja entra a l'agent
    end
    Note over C: el text surt mentre parles; la feina ja està feta
    T->>C: pares de parlar
    Note over C: 0,8 s de silenci, no 2,5 s
    C->>A: només la cua que no s'ha processat (1,5-2 s d'àudio)
    A-->>C: text definitiu: ~1,5 s després de parar
    C->>G: ja el té; comença a generar
    G-->>C: frase 1 de la resposta
    C->>V: frase 1
    V-->>C: WAV de la frase 1 (~1 s)
    C-->>T: se sent: ~2,5-3 s després de parar
    Note over C,G: les frases 2, 3 i següents es generen i es sintetitzen mentre sonen
```

### 4.4 El mateix, en xifres

| Fita, des de deixar de parlar | Avui (tot al final) | Amb finestres i frase a frase |
|---|---|---|
| Text definitiu a la pantalla | ~3,4 s | ~1,5 s |
| Se sent la primera paraula de la resposta | ~8 s, i pot ser més si la resposta és llarga | ~2,5-3 s |
| Risc de perdre el que has dit | tot: una gravació sencera | cap: finestres petites |
| Àudio que s'envia d'una sola vegada | 8-300 s | mai més de 4-6 s |

### 4.5 On cauran els temps, de més a menys

1. **Els 2,5 s de silenci.** Són el tros més gros i no costa res de rebaixar-lo a 0,8-1,0 s: la
   detecció per arrelament (`SPEECH_RISE`, `SPEECH_HANG`) ja està feta i ja té proves. És el primer
   botó que prem.
2. **Sintetitzar tot el text de cop.** Amb una resposta de 19,5 s d'àudio, Matxa triga 5,58 s abans
   de res. Frase a frase, la primera surt en 0,6-1,0 s.
3. **La transcripció dins del camí crític.** Ara hi posa 0,85 s. Amb finestres, el que queda després
   de parar és només la cua (0,7 s) i el text ja gairebé el tens; si a més l'agent ja ha començat amb
   el prefix, l'única espera real és la seva.
4. **El LLM.** És el número que no hem mesurat net, i el que mana quan la resposta és llarga. Si són
   segons, el preprocessament encara val més: comences a generar abans que acabis de parlar. El risc
   és equivocar-se amb una paraula a mitges; per això la primera passada amb el prefix s'ha de provar
   amb calma i amb un llindar clar.
5. **La xarxa i el base64.** 0,02 s. No és pas el camí.

### 4.6 Un sostre que hem trobat pel camí (important)

Provant fins on aguanta el teu Whisper: una petició de 120 s ha fet caure el servidor
(`vk::Queue::submit: ErrorDeviceLost`, rerefons Vulkan), i una de 200 s l'ha deixat sense resposta;
després d'això el procés `whisper-server` de la màquina `192.168.122.94` ha quedat mort i cal
tornar-lo a arrencar (`~/llama-run.sh`). Conseqüències per al pla:

- El sostre de 120 s que hi havia **no era només un número**: cobria un punt feble real del servidor.
- Per això el dictat per finestres és també un paracaigudes: mai no s'envien més de 4-6 s d'una
  sola vegada, i si una finestra falla no es perd res.
- Per a la veu en directe, amb torns curts (el que es parla en una frase), el teu servidor va sobrat:
  0,7-0,9 s per finestra.

**Arrencat de nou el 2026-12-12, només amb la CPU** (a petició meva i amb el teu vist i plau), amb la
mateixa comanda del teu `~/llama-run.sh` i amb `-ng`. Aguanta els 65 s d'àudio sense morir, però surt
cara per a l'ús en directe:

| Durada de la gravació | GPU (abans de morir) | CPU (d'avui) |
|---|---|---|
| 2 s | 0,66 s | ~15-20 s |
| 10 s | 0,85 s | 15,2 s |
| 65 s | mor (`ErrorDeviceLost`) | 38,2 s |

La CPU no té un sostre tan baix, però arrossega uns 15 s que no depenen de la durada: per a un torn de
veu, això no serveix. Abans de plantar cap botó nou cal tornar a la GPU amb prou memòria — o bé fer
les finestres de 3-4 s, que és el que de tota manera proposa la fase 1.

---

## 5. El paquet propi, com el plantejo

Ja és decidit: ho fem amb un paquet nostre. Només cal triar-ne el nom; la proposta és
`dsh-voice-assistant`, al mateix lloc que el teu `dsh-whisper-speech`
(`~/projectes/varis/dsh-voice-assistant`), enllaçat al perfil amb `link:` i sense dependre de res
que no tinguis ja.

### 5.1 Les files que portaria

```yaml
- insert:
    - id: voice-assistant
      name: 'dsh-voice-assistant'
      config:
        ttsBaseUrl: http://192.168.122.94:8082/v1
        ttsModel: matxa-v2-ca
        windowSeconds: 2          # mida de finestra del dictat mentre parles
        silenceMs: 900            # el que cal deixar de parlar per tancar el torn
        overlapSeconds: 1         # encavalcament entre finestres
```

Més les dues files que ja hem pujat al perfil per al sostre de durada (secció 3).

### 5.2 Què hi ha a dins

- **Part d'amfitrió**: una crida a `POST {ttsBaseUrl}/audio/speech` per frase i un espai de noms
  propi (`voice`) perquè el client demani «llegeix això». No toca el contracte de veu de DSH, que
  continua sent de fitxer sencer.
- **Part de client**: el botó nou, la gravació per finestres (el que fa la fase 1) i la reproducció
  del WAV que torna, amb el micròfon en pausa mentre l'aplicació parla (o amb la cancel·lació d'eco
  que el navegador ja aplica).

### 5.3 El que hem après de Matxa, i que canvia el disseny

Hem comprovat l'endpoint avui i funciona:

| Fet | Detall |
|---|---|
| On és i quin model | `http://192.168.122.94:8082/v1`; un sol model, `matxa-v2-ca` |
| Ruta i format | `POST /v1/audio/speech` a la manera d'OpenAI; respon WAV de 22.050 Hz, un canal, 16 bits; `mp3` també funciona |
| Veus | no n'hi ha tria: el paràmetre `voice` s'ignora (la resposta és idèntica amb qualsevol valor) |
| El paràmetre `model` | tampoc no es valida: amb un nom inventat igualment dona àudio. El paquet no hi pot comptar |
| `stream` | l'accepta però no l'usa: torna un sol cos sencer, no trossos |
| Error | amb text buit respon 400 i un missatge clar (`input buida`) |
| Temps | 0,59 s per una frase d'1,35 s; 2,86 s per 10,6 s; 5,58 s per 19,5 s |
| Tancament del cercle | Whisper transcriu bé la veu de Matxa: hem sintetitzat català, l'hem tornat a transcriure i ha sortit igual |

D'aquí surten dues decisions de disseny: **sintetitzar frase a frase** (els temps ho demanen) i **no
reproduir mai la veu de l'aplicació mentre el micròfon recull**, perquè el torn es tallaria sol.

### 5.4 El botó, i per què separat del micròfon

La ranura on viu ja la fa servir el micròfon d'avui (`conversation.input.activity`,
`client-ui-voice-input/src/client/mount.ts:54`), així que un segon botó al costat és un canvi petit
i reversible. Tres camins:

| Opció | Com és | Valoració |
|---|---|---|
| **A. Botó separat, al costat del micròfon** | un micròfon amb tres espurnes; etiqueta «Assistent de veu»; un anell que canvia d'estat (escolta, pensa, parla) | **recomanada**: es descobreix tot sol, i el micròfon de sempre segueix significant el que sempre ha significat — escriure al camp de text |
| B. Dins del mateix botó, amb un desplegable o una pulsació llarga | un sol botó, dos modes | estalvia espai, però ningú no ho descobrirà i barreja dos significats diferents |
| C. Un botó que canvia d'icona segons el mode | la icona indica si dictes o converses | obliga a encertar l'estat; si l'usuari no se n'adona, parla al mode equivocat |

S'hi necessita un joc d'icones igualment, perquè el mode d'assistent té quatre estats visibles
(aturat, escoltant, pensant, parlant); comencem amb un dibuix vectorial senzill, fet a mà, amb el
mateix traç que les icones del voltant, i amb una etiqueta llegible en català i una descripció per
als lectors de pantalla. Al telèfon, més tard, el mateix botó al costat del botó flotant del
micròfon.

---

## 6. El pla, per fases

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

## 7. On viu cada peça (i què no pot ser un plugin)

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

## 8. El que sabíem i no sabíem, després de les proves d'avui

| Dubte | Estat |
|---|---|
| Què fa el teu Whisper amb peticions curtes i repetides | **resolt**, secció 4.1: 0,66 s per 2 s, 0,85 s per 10 s, 1,29 s per 30 s. `stream: true` no fa res i `verbose_json` no porta marques de temps, així que el servidor no dona cap ajuda per al flux |
| Quina veu sintetitzada en català | **resolt**: Matxa v2 a `:8082`, una sola veu, WAV de 22.050 Hz, 0,59 s per una frase curta (secció 5.3) |
| On viu la conversa de veu | **resolt**: en un paquet nostre, amb una part d'amfitrió i una de client (secció 5). Així el mòbil la pot fer servir més endavant sense tornar-la a inventar |
| Fins on aguanta el Whisper una gravació llarga | **resolt, i és una mala notícia**: 120 s li fan perdre la GPU i se'n va el procés (secció 4.6) |
| Primer token del teu LLM, mesurat en sec | **obert**. Amb la càrrega al damunt hem vist 6-11 s per a una resposta de 24 tokens; caldrà mesurar-ho amb la màquina parada, perquè és el número que mana a la fase 4 |
| Quin model de flux aguanta el català | **obert** (estudi, secció 3.6). Si no n'aguanta cap, la fase 3 es queda en una fase 1 amb finestres i no passa res: la fase 4 funciona igualment |
| Si la GPU aguanta una gravació de 90-120 s | **obert**: avui la VM corre amb la CPU (`-ng`), que no mor però triga uns 15 s per torn. Cal tornar-hi amb memòria de sobres |

---

## 9. Les decisions, ja preses

1. **Torn per torn, no bidireccional.** Tu parles, l'aplicació escriu, tu acabes, l'aplicació
   processa i contesta. No cal un canal obert de dalt a baix per a això, i per tant la fase 3 deixa
   de ser un requisit: és una millora.
2. **El sostre de durada, pujat a 300 s** (secció 3). Pendent de reiniciar `dsh web` perquè faci
   efecte, i amb l'avís del servidor Whisper: mentre la VM no estigui arreglada, una gravació de
   tres minuts la matarà.
3. **Ho fem amb un paquet nostre.** Proposta de nom: `dsh-voice-assistant`, al costat del teu
   `dsh-whisper-speech`, enllaçat amb `link:`.
4. **La veu sintetitzada és Matxa**, frase a frase.
5. **El botó d'assistent va al costat del micròfon**, no dins seu, amb espurnes i un anell d'estat
   (secció 5.4). Queda per decidir l'etiqueta exacta: proposem «Assistent de veu».

I queda una sola decisió oberta: **si l'aplicació llegeix sempre la resposta o només quan entres en
el mode d'assistent**. Recomanació: només en el mode d'assistent, perquè llegir-ho tot de per si
molesta en la feina normal.

## 10. Ordre recomanat

Amb el gir de torn per torn, l'ordre més curt cap a «parlo i em contesta» és aquest:

```
fase 1 (web: dictat per finestres, ja escriu mentre parles)
   → fase 4a (web: l'aplicació llegeix la resposta, frase a frase)
      → fase 2 (el mateix, al mòbil)
         → fase 4b (mode assistent amb torns: botó, estats, altaveu)
            → fase 3 (reconeixement de flux de veritat, si encara cal)
               → fase 5 (mode assistent al mòbil)
```

La fase 4a abans que la 2 perquè és on es veu si el cercle es tanca de pressa; fins que no se sent
la primera paraula en menys de tres segons, val més no plantar cap botó nou.
Total estimat del camí fins al mode assistent a la web (fases 1, 4a i 4b): **unes 8 sessions
(est.)**. La fase 1 sola ja canvia com s'escriu amb veu, i començar per la web no és una preferència
estètica: és l'únic lloc on avui ja hi ha micròfon, català i altaveu, i per tant l'únic on es pot
provar res en un dia.
