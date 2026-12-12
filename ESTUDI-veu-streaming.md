# Dictat i assistent per veu en directe — DSH Mobile

Data de l'estudi: 2026-12-10. Pregunta d'origen: *es pot fer dictat en directe, que escrigui el que
ja sap? O Whisper no ho fa? I després un mode assistent per veu: parlo, ho transcriu, els fragments
van passant al processament com en un flux, així ja surt text, pot funcionar la síntesi de veu i la
resposta és més ràpida.*

**Actualització 2026-12-11:** el pla per executar-ho, fase per fase i començant per la web, és
a [`PLA-veu-directe.md`](PLA-veu-directe.md). Aquí hi resta l'estudi, els models i les mesures.

Abast: micròfon d'Android → servidor (un servidor compatible amb Whisper o el harness DSH) → agent
LLM → (síntesi de veu) → reproducció. DSH Mobile es connecta per **xarxa local, `Relay`, `Termux` o el
harness integrat a l'app** (`README.md#L101`).

Mètode: tot allò que s'afirma amb una xifra prové d'una font consultada el 2026-12-10 (enllaç a la
secció 6). Les xifres marcades **(est.)** són estimacions pròpies per dimensionar, no mesures. No he
trobat dades publicades verificables dels serveis comercials de transcripció ni del número de 320 ms
que se sol citar de l'API en temps real d'OpenAI: **no** les faig servir per al pressupost.

---

## Resum executiu

1. **El model Whisper no és de flux continu.** Treballa sempre sobre una finestra de 30 s i genera
   text de manera autoregressiva: no emet paraules «a mesura que entra l'àudio». La resposta curta a
   «Whisper no ho fa?» és: **no ho fa sol**.
2. **L'endpoint `/v1/audio/transcriptions` tampoc és transcripció de micròfon en directe.** A
   l'especificació d'OpenAI hi ha `stream: true` amb esdeveniments d'enviament per trossos
   (`transcript.text.delta`, `transcript.text.done`), però és *transcripció de fitxer*: l'àudio ja ha
   arribat sencer i que es mogui per trossos afecta només la **sortida**, mentre el model processa. A
   més, el model `whisper-1` no accepta `stream`; ho accepta el model nou `gpt-transcribe`.
3. **Els servidors propis que s'usen avui no implementen aquest enviament per trossos.** El servidor
   de `whisper.cpp` és un `POST /inference` multipart senzill, sense enviament progressiu; els
   adaptadors de `faster-whisper`, tampoc. Per tant, contra el servidor Whisper de l'usuari **no es
   rep cap fragment intermedi, ni tan sols de sortida**.
4. **El dictat incremental «que escriu el que ja sap» sí que és possible, i és una tècnica
   estàndard**: alimentar el mateix endpoint amb finestres creixents o lliscants i, al client, fixar un
   **prefix estable** (les paraules en què coincideixen diverses passades) i deixar la **cua oberta a
   reescriptura**. Ho fan `whisper-stream` de `whisper.cpp` (`--step 500 --length 5000`, o `--step 0`
   amb detecció de veu), `ufal/whisper_streaming` (acord local amb latència adaptativa, ~3,3 s de
   mitjana) i `WhisperLive`.
5. **El costat client de DSH Mobile ja té aquesta experiència escrita** per al reconeixedor del
   sistema (`mergePartial()`, amb prefix estable i cua inestable). Canviar de motor és, sobretot,
   canviar *qui* produeix aquests dos fragments, no pas reescriure la interfície.
6. **El coll d'ampolla actual de l'app no és Whisper, sinó el silenci d'acabament**: el reconeixedor
   d'Android es configura amb 2.000 i 2.500 ms de silenci abans de tancar
   (`ui/voice/AndroidSpeechEngine.kt#L84-L85`). Això sol ja són uns 2 s de latència per torn.
7. **Hi ha models que sí que són de flux continu i van molt més ràpids per a veu en directe**: Moonshine
   (18–802 ms entre el final de la parla i la transcripció final, segons el model i el dispositiu),
   `sherpa-onnx` (transductor i *zipformer* en flux continu, per a Android i Node) i Vosk (flux
   continu, i **amb català verificat**). Whisper, comparat a la pàgina de Moonshine, trigava entre
   1.940 i 11.286 ms a fer la mateixa feina.
8. **El harness DSH ja incorpora un reconeixedor local**: els paquets
   `packages/experimental/speech-to-text` (registre de proveïdors, preparació amb el pas `vad`) i
   `speech-to-text-sensevoice` (`sherpa-onnx` + detecció de veu Silero, amb `acceptWaveform` de
   mostres a 16 kHz). L'opció recomanada se sosté sobre això; no cal inventar un servei nou.
9. **Per al mode assistent, el guany no ve de l'ASR sinó de les superposicions**: (a) passar la
   transcripció *provisional* a l'agent mentre encara es parla, (b) arrencar la síntesi de veu frase a
   frase mentre l'LLM encara genera, (c) reproduir mentre la síntesi continua. Els punts (b) i (c) són
   els que fan que «ja surti text i ve abans», i són barats i no empitjoren la qualitat.
10. **Recomanació**: **A** ara (dictat incremental contra l'endpoint actual, sense canviar
    l'API), **B** tot seguit (un sol canal en directe amb fragments al harness, sobre `sherpa-onnx`),
    **C** després (flux superposat per a l'assistent, amb síntesi frase a frase i tall per
    interrupció). Les xifres previstes són a la taula de la secció 5.

---

## 1. L'endpoint `/v1/audio/transcriptions` pot enviar text en directe?

### 1.1 Què diu l'especificació d'OpenAI (revisió de la documentació del 2026-12)

Font: <https://developers.openai.com/api/docs/guides/speech-to-text>

- La guia separa dos casos: fer transcripció d'un enregistrament ja acabat o d'una petició d'àudio
  acotada, i *enviar text mentre el model processa el fitxer*. Per a àudio que encara arriba del
  micròfon, la guia remet a una altra pàgina (transcripció en directe).
- `stream: true` retorna esdeveniments d'enviament progressiu: primer `transcript.text.delta` (amb
  `delta` i `segment_id`) i al final `transcript.text.done` amb el text complet. Per a
  diaresització (`response_format="diarized_json"`) s'hi afegeix `transcript.text.segment`.
- **`whisper-1` no accepta `stream`**; el model recomanat per a fitxers és `gpt-transcribe`.
- Per a micròfon hi ha una **API diferent**, no la de transcripcions: la guia de transcripció en
  directe obre una sessió en temps real (`/v1/realtime?intent=transcription`), amb àudio PCM de 16 bits
  i un sol canal a 24 kHz, fragments a `conversation.item.input_audio_transcription.delta`, tancament
  de torn amb `input_audio_buffer.commit` i correlació per `item_id` (l'ordre entre torns no està
  garantit). Hi ha un paràmetre de retard (`delay`: `minimal` … `xhigh`), i en el cas recomanat la
  detecció del final de torn la fa el client.
- `chunking_strategy` (`auto` | `vad`, `silence_duration_ms` per defecte 200, `vad_threshold`)
  s'aplica només a àudio de més de 30 s amb diaresització; la documentació diu que la segmentació es
  fa amb **Silero VAD**.

> Nota de sensibilitat de versió: aquesta documentació és recent i ja parla de `gpt-transcribe`,
> `gpt-live-transcribe` i `gpt-realtime-translate`, i anuncia la retirada de
> `/v1/audio/translations` per al 2027-02-26. Abans d'implementar res, cal confirmar què implementa el
> servidor concret, perquè *la majoria de servidors allotjats pels usuaris fan la versió antiga i
> mínima*.

### 1.2 Què fan realment els servidors propis (el cas de l'usuari)

| Servidor | Transport | Fragments intermedis? |
|---|---|---|
| `whisper-server` de `whisper.cpp` | `POST /inference` multipart (compatible amb OpenAI) | **No**, una sola resposta. Té detecció de veu pròpia (`--vad`, `-vt`, `-vspd`, `-vsd`) |
| `whisper-stream` de `whisper.cpp` | eina de línia d'ordres (no HTTP): executa Whisper sobre finestres lliscants i imprimeix el text acumulat | **Sí**, simulat al client: `--step 500 --length 5000`; `--step 0` = finestra lliscant amb detecció de veu (`-vth` ~0,6) |
| Adaptadors de `faster-whisper` compatibles amb OpenAI | `POST` multipart | Normalment **no**. `speaches` declara que admet enviament per trossos i transcripció en directe |
| `WhisperLive` | **WebSocket** per al flux + `--enable-rest` per a un endpoint compatible amb OpenAI | **Sí** (pel WebSocket, no pel REST) |

Conclusió operativa: si l'usuari té un servidor `/v1/audio/transcriptions` estàndard, **no rebrà cap
fragment intermedi**. Tot el que es pugui mostrar en directe l'haurà de produir el client (secció 2) o
caldrà un endpoint nou (opció B).

**Comprovat el 2026-12-12** contra el servidor de l'usuari (`whisper.cpp`, rerefons Vulkan, darrere
d'un adaptador propi): `stream: true` s'accepta però la resposta torna sencera, i
`response_format: verbose_json` respon només amb el text, sense marques de temps. El servidor aguanta
peticions curtes i repetides en menys d'un segon, però una petició de 120 s li fa perdre la GPU
(`ErrorDeviceLost`). Les xifres i el que se'n segueix són a `PLA-veu-directe.md`, seccions 4.1 i 4.6.

### 1.3 Per què Whisper no pot ser de flux continu

- L'entrada sempre es redimensiona a una **finestra de 30 s**; si el tros és curt, la resta s'omple de
  silenci, i això és còmput llençat.
- El **codificador no és causal**: ha de veure tota la finestra abans de generar el primer fragment de
  text.
- La part generadora només pot condicionar sobre el text **ja generat** (memòria de 224 fragments de
  context), de manera que tornar a passar la mateixa finestra pot canviar el que ja s'havia escrit.

Per això tots els projectes de «Whisper en directe» fan el mateix: **tornar a executar Whisper sobre
finestres i posar-se d'acord entre passades**, que és la tècnica de la secció 2.

---

## 2. Dictat incremental sobre un endpoint que no envia fragments

### 2.1 La tècnica: finestres + prefix estable + recàlcul de la cua

```
mic → memòria intermediària PCM a 16 kHz i un canal
cada `step` (p. ex. 1 s) s'envia la finestra [final de finestra - length, final] (p. ex. 5 s)
resposta k → paraules W_k
prefix_estable = paraules en què coincideixen les últimes N respostes (N≥2)
cua = la resta; es reescriu amb la resposta següent
detecció de veu (silenci ≥ 200–500 ms) → última passada amb la finestra completa → text final
```

Paràmetres de referència (verificats a `whisper.cpp`): `--step 500 --length 5000` (passos de 0,5 s
dins una finestra de 5 s) i `--step 0` (finestra lliscant amb detecció de veu, `--length 30000`,
llindar `-vth` ~0,6).

El **prefix estable** és la peça que evita que la interfície salti. Sense això, cada passada reescriu
tot el que hi ha al camp de text i el dictat sembla trencat. La política més simple i robusta: *no fixar
cap paraula fins que dues o tres passades consecutives hi coincideixin* (el que la literatura anomena
acord local).

### 2.2 Qui ho fa així (referents)

| Projecte | Què aporta |
|---|---|
| `ggml-org/whisper.cpp` — mode `stream` | Implementació de referència de finestres lliscants sobre Whisper pur |
| `ufal/whisper_streaming` | Política d'acord local amb **latència adaptativa** segons la dificultat de la veu; uns **3,3 s** de latència mitjana a l'article de demostració (IJCNLP-AACL 2023). Projecte successor: `SimulStreaming` |
| `collabora/WhisperLive` | Servidor gairebé en directe amb `faster-whisper`, TensorRT o OpenVINO; WebSocket + `--enable-rest`, i client amb segmentació manual de l'àudio |
| `speaches-ai/speaches` | Servidor compatible amb OpenAI amb enviament per trossos i transcripció en directe |
| `Softcatala/whisper-ctranslate2` | Eina d'ordres sobre `faster-whisper` ( útil pel català) |

### 2.3 Problemes i solucions

| Problema | Per què passa | Solució |
|---|---|---|
| Paraula tallada per la vora de la finestra | La finestra talla un so a l'atzar | Finestres superposades (`step < length`); restaurar un marge d'àudio abans del segment (a DSH ja existeix `vadOnsetPaddingSeconds`, per defecte **0,3 s**: `speech-to-text-sensevoice/src/config.ts#L71`) |
| Duplicats a la unió de passades | Dues finestres transcriuen el mateix tros | Conciliar per prefix estable (acord local) en lloc de concatenar textos |
| La cua canvia constantment | Whisper torna a generar amb un context diferent | Mostrar la cua com a esborrany i fixar només el prefix acordat (ja fet a `DictationText.kt#L106`) |
| Cost de càlcul multiplicat | Cada volta es processen `length` segons | Passos més llargs, detecció de veu per no processar silenci, models petits o quantitzats, o models de flux continu nadius |
| Al·lucinacions i repeticions | Context acumulat entre segments | `condition_on_previous_text=False` (a canvi, més repeticions en silenci), detecció de veu més exigent, llindars de «no hi ha veu» |
| Cada petició paga un viatge d'anada i tornada | Una petició HTTP per finestra | Un sol canal (manteniment viu de la connexió; millor WebSocket o enviament progressiu); amb `Relay` (30–60 ms est.) es multiplica pel nombre de passades |
| Final de torn mal detectat | No se sap quan l'usuari ha acabat | Silero VAD (a DSH per defecte: llindar 0,5 i silenci mínim **0,5 s**: `config.ts#L68-L70`) en lloc d'un temporitzador fix de 2–2,5 s |

### 2.4 A DSH Mobile, el client ja està fet

| Peça | On | Què fa |
|---|---|---|
| Fusió de prefix estable i cua | `app/src/main/java/com/labteto/dshmobile/ui/voice/DictationText.kt#L106` (`mergePartial(stable, unstable)`) | Exactament la política de la secció 2.1; la documentació del fitxer ja diu que cada servei dona un model diferent (alguns retornen tot el text corrent com a `stable`) |
| Text final i pla B | `DictationText.kt#L124` (`chooseFinalText`) | Si el resultat final és pitjor que l'últim parcial, es conserva l'últim parcial |
| Connexió del flux | `DictationController.kt#L297` (`onPartial`) i `#L316` (`complete(chooseFinalText(...))`) | Ja hi ha un circuit `parcial → parcial → final` |
| Resistència als temps d'espera exhaurits | `DictationController.kt#L215` i `#L329-L330` | Si no hi ha coincidència o expira el termini, es conserva el parcial en lloc de perdre el text |
| Criteri d'acabament actual | `AndroidSpeechEngine.kt#L84-L85` i `HarnessSpeechEngine.kt` (`SILENCE_LEVEL`, `SPEECH_RISE`, `SPEECH_HANG`, `SILENCE_MILLIS`) | 2.000 ms i 2.500 ms de silenci al reconeixedor del telèfon; el motor del harness es tanca al cap del mateix marge (2.500 ms) de silenci, mesurant ell mateix el nivell, perquè un fitxer sencer no diu on acaba la veu: **aquesta és la latència dominant avui**. Doble criteri amb histèresi: hi ha veu quan el nivell és per sobre de la banda de l'indicador o puja 10 dB per sobre del soroll de fons que la mateixa gravació ha registrat, i la pausa comença quan el nivell torna a quedar-se a menys de 5 dB d'aquell soroll de fons. Es mesura contra el soroll de fons i no contra el pic perquè el pic d'una frase és una sola síl·laba, i les paraules que venen després en són més fluixes |
| Idiomes | `DictationLanguage.kt#L28` | Dotze entrades, inclosa `ca → ca-ES` |
| Codi d'idioma que rep el harness | `SpeechLimits.kt` (`speechLanguageAsk`) | El que declara la llista d'idiomes del proveïdor; si no hi és, el seu `auto`; si aquest tampoc no hi és, no se'n diu cap i llavors mana la configuració de l'harness. Mai una cadena buida: l'harness la llegeix com un idioma desconegut i refusa la gravació |

Per tant, l'opció A és **canviar el motor que omple `stable` i `unstable`**, no refer la interfície.

---

## 3. Alternatives realment de flux continu

### 3.1 Moonshine (mesurat)

Font: <https://moonshine-voice.readthedocs.io/en/latest/moonshine-vs-whisper/> (latència mitjana entre
el final de la parla i l'entrega de la transcripció final; la prova alimenta l'àudio a trossos).

| Model | WER | Paràmetres | Portàtil | x86 GNU/Linux | Raspberry Pi 5 | telèfon Google | tauleta Apple |
|---|---|---|---|---|---|---|---|
| Moonshine `medium` en flux continu | 6,65 % | 245 M | **59 ms** | 269 ms | 802 ms | 420 ms | 174 ms |
| Whisper `large-v3` | 7,44 % | 1,5 B | 11.286 ms | 16.919 ms | no publicat | — | — |
| Moonshine `small` en flux continu | 7,84 % | 123 M | **38 ms** | 165 ms | 527 ms | 234 ms | 95 ms |
| Whisper `small` | 8,59 % | 244 M | 1.940 ms | 3.425 ms | 10.397 ms | — | — |
| Moonshine `tiny` en flux continu | 12,00 % | 34 M | **18 ms** | 69 ms | 237 ms | 92 ms | 37 ms |
| Whisper `tiny` | 12,81 % | 39 M | 277 ms | 1.141 ms | 5.863 ms | — | — |

Els mateixos autors expliquen la mètrica: en una interfície de veu l'objectiu és **per sota de 200 ms**
entre el moment que l'usuari deixa de parlar i el moment que l'app fa res; els models de flux continu
fan la feina mentre es parla. Limitació per a nosaltres: **els models de Moonshine no inclouen el
català** (anglès i poc més).

### 3.2 `sherpa-onnx` (transductor i *zipformer* en flux continu; Android i Node)

- Té reconeixedors **de flux continu** (`OnlineRecognizer`, transductor i *zipformer*) amb interfícies
  per a Kotlin/Android, Python, C++, i un paquet per a Node (`sherpa-onnx-node`) que **el harness DSH
  ja fa servir**.
- El paquet `speech-to-text-sensevoice` del harness (`src/inference.ts#L41-L52`) crea un
  `OfflineRecognizer` i un detector de veu Silero, i alimenta les mostres amb `acceptWaveform` a 16 kHz:
  el camí de l'àudio ja és incremental; **només falta que el reconeixedor ho sigui** (canviar
  `OfflineRecognizer` per un `OnlineRecognizer` i emetre fragments).
- Limitació: SenseVoice (multilingüe) no és de flux continu, i per al català cal verificar quins models
  de flux continu de `sherpa-onnx` el cobreixen.

### 3.3 Vosk (flux continu, i **català verificat**)

<https://alphacephei.com/vosk/> — interfície de flux continu real (s'envien trossos i es reben paraules
amb marca de temps), models d'uns 50 MB, funciona fora de línia a Android, `iOS` i Raspberry Pi, i **la
llista de models inclou el català**. Qualitat per sota de Whisper o Moonshine, però amb latència de flux
continua nativa i sense servidor.

### 3.4 Models de NVIDIA (Parakeet i Canary)

`nvidia/parakeet-tdt-0.6b-v2` (0,6 B, arquitectura FastConformer-TDT, llicència `cc-by-4.0`): excel·lent
per a feina **per lots** amb GPU i taxes d'error molt bons (1,69 % a la prova neta de LibriSpeech,
3,19 % a l'alterna, 9,74 % a la de conversa extensa i 11,16 % a la de reunions). La versió 3 afegeix
**25 llengües europees**: *cal verificar si el català hi és abans de comptar-hi*. No és de flux continu
d'entrada com els models de les seccions 3.1 i 3.2, però és l'opció amb millor relació qualitat i
rendiment si el servidor té GPU.

### 3.5 Serveis comercials (no allotjats per l'usuari)

- OpenAI té tres camins documentats: transcripció en directe (secció 1.1), sessió en temps real (veu a
  veu amb eines) i **GPT-Live**, que la documentació recomana per a aplicacions conversacionals noves
  perquè pot escoltar mentre l'usuari parla i mantenir la conversa en marxa mentre un agent de rerefons
  raona, fa servir eines o acaba una tasca.
- Els proveïdors comercials de transcripció en directe: **no n'he verificat cap xifra** en aquesta
  passada. Entrar-hi implicaria que l'àudio surt de la xarxa local (privadesa) i un cost per minut.

### 3.6 Suport del català (clau, perquè l'app ja dicta en `ca-ES`)

| Motor | Català | Font |
|---|---|---|
| Whisper (variants `large-v3`, `base`…) | **Sí** | models multilingües de Whisper; al voltant, `whisper-ctranslate2` de Softcatalà |
| Vosk | **Sí** | llista de models de alphacephei.com |
| Moonshine | **No** | pàgines dels models de Moonshine |
| `sherpa-onnx` i SenseVoice | **A verificar** | catàleg de models de `sherpa-onnx` |
| Parakeet v2 | No (anglès) | targeta del model; la v3 declara 25 llengües europees, a verificar |
| Reconeixedor d'Android (avui) | **Sí** (`ca-ES`) | `DictationLanguage.kt#L28` |

---

## 4. El flux complet de l'assistent i on s'encavalca cada etapa

```
mic → detecció de veu → ASR incremental → final de torn → agent LLM (fragments) → tall per frases → síntesi → reproducció
      └──── encavalcament A ────┘          └─ encavalcament B ─┘  └ encavalcament C ┘
```

### 4.1 Pressupost per etapa

| Etapa | Cost habitual | Què pot amagar darrere | Font |
|---|---|---|---|
| Captura del micròfon i memòria intermediària | 20–100 ms (est.) | — | — |
| Pujada de l'àudio (100 ms PCM a 16 kHz, un canal = 3,2 kB; base64, un 33 % més) | xarxa local: anada i tornada d'1–5 ms; `Relay`: 30–60 ms (est.) | flux per WebSocket | — |
| ASR amb Whisper en finestres | primera paraula visible: `length` + temps de generar; text final: uns 3,3 s de mitjana a `whisper_streaming` | — | aclanthology 2023.ijcnlp-demo.3 |
| ASR amb Whisper d'una sola tacada (avui) | factor temps real × durada; per exemple `small` quantitzat a 8 bits, factor ~0,13 sobre un i7-12700K (1 min 42 s per a 13 min d'àudio) | — | comparativa de `faster-whisper` |
| ASR de flux continu (Moonshine) | **18–802 ms** després del final de la parla | — | pàgina de comparació de Moonshine |
| Final de torn (detecció de veu) | 200 ms de silenci per defecte a la guia d'OpenAI; 500 ms a DSH (`minSilenceSeconds`); **2.000–2.500 ms a l'app avui** | — | `AndroidSpeechEngine.kt#L84-L85` |
| Agent LLM: primer fragment | cal mesurar-ho amb el model i la ruta de l'usuari | l'usuari encara no ha acabat de parlar (encavalcament A) | mesurament propi |
| Síntesi de veu: primer àudio | motors locals lleugers: Kokoro (82 M, llicència Apache-2.0) i Piper (amb espeak-ng integrat); tots dos van a CPU | encavalcament B: sintetitzar la primera frase mentre l'LLM continua | fitxes dels projectes |
| Reproducció | memòria intermediària de 50–150 ms (est.) | comença abans que la síntesi hagi acabat (encavalcament C) | — |

Factors de temps real derivats (13 minuts d'àudio = 780 s; taules publicades per `faster-whisper`):

| Implementació | Model | Temps | Factor temps real (derivació meva) |
|---|---|---|---|
| `openai/whisper`, precisió mitjana, GPU de 8 GB | `large-v2` | 2 min 23 s | ~0,18 |
| `whisper.cpp` amb atenció ràpida, GPU | `large-v2` | 1 min 05 s | ~0,08 |
| `faster-whisper`, precisió mitjana, GPU | `large-v2` | 1 min 03 s | ~0,08 |
| `faster-whisper`, 8 bits, GPU | `large-v2` | 59 s | ~0,08 |
| `faster-whisper`, lots de vuit, GPU | `large-v2` | 17 s | ~0,02 |
| `openai/whisper`, 32 bits, CPU de 8 fils | `small` | 6 min 58 s | ~0,54 |
| `whisper.cpp`, 32 bits, CPU | `small` | 2 min 05 s | ~0,16 |
| `faster-whisper`, 8 bits, CPU | `small` | 1 min 42 s | ~0,13 |
| `faster-whisper`, lots de vuit, CPU | `small` | 51 s | ~0,065 |

Lectures importants:

- A CPU, un Whisper `small` amb factor ~0,13 pot anar en directe per a **un sol flux** d'àudio
  (0,13 < 1), però si cada segon es reenvia una finestra de 5 s, es fan cinc passades per segon de
  parla: càrrega ~0,65 del temps real per usuari. **Un sol usuari va còmode; dos o tres, al límit.** Per a
  diversos fluxos simultanis cal GPU, passos més llargs o un model de flux continu natiu.
- Amb GPU (factor ~0,08 sobre `large-v2`), les mateixes cinc passades costen ~0,4: viable i amb bona
  qualitat.

### 4.2 Les tres superposicions que fan que la resposta «ja surti» abans

**A. Transcripció provisional → agent (especulatiu).** Mentre l'usuari parla, l'agent ja pot començar a
raonar sobre el prefix estable. Guany: d'1 a 3 s. Riscos: que s'equivoqui amb la cua, que activi eines
amb instruccions incompletes i que es pagui la feina llençada. Regla segura: començar només el raonament
i el pla (sense eines ni efectes) i **tornar a enviar o cancel·lar** quan arribi el text final. A DSH,
les crides de veu no envien res a l'agent (`api-speech-to-text/src/index.ts#L33`), així que afegir-ho
seria una decisió conscient de disseny, no un efecte colateral.

**B. Agent → síntesi frase a frase.** No esperar el text complet. La síntesi local ja ve per frases: a
Kokoro, `pipeline(text, voice=…)` retorna un generador que entrega un tros d'àudio per frase, de manera
que se'n pot reproduir el primer just quan l'LLM encara escriu el segon. És el guany més gran per al
mode assistent, amb un cost d'implementació baix.

**C. Síntesi → reproducció.** Començar a reproduir amb la primera memòria intermediària (50–150 ms,
est.) i deixar que la síntesi l'ompli. Cal **tall per interrupció**: si l'usuari torna a parlar, aturar
la reproducció i cancel·lar la síntesi i la generació.

### 4.3 Taula comparativa de latència (final de la frase → text visible / resposta audible)

| Enfocament | Primer text parcial | Text final després de deixar de parlar | Nota |
|---|---|---|---|
| Avui: reconeixedor d'Android amb 2,0–2,5 s de silenci | ~0,3–1 s (est.) | **~2–3 s** (ho decideix el silenci) | `AndroidSpeechEngine.kt#L84-L85` |
| A: Whisper actual amb finestres al client (xarxa local, `small` a 8 bits) | ~2 s | ~1,5–2,5 s (est.) | cap canvi d’API; multiplica el càlcul |
| B: canal en directe al harness (`sherpa-onnx` i Silero, xarxa local) | ~0,5–1 s (est.) | ~0,5–1 s (est.) | un sol canal; l'anada i tornada queda amagada |
| B+: Whisper en finestres amb GPU (`large-v3`) | ~1–1,5 s | ~1–2 s | qualitat de Whisper, cost de GPU |
| C: Moonshine en flux continu (servidor x86 o telèfon) | <0,2 s | **0,02–0,8 s** | mesurat; sense català |
| C: Vosk en flux continu (al dispositiu) | <0,5 s | ~0,3–1 s (est.) | té català; precisió més baixa |
| Serveis comercials de veu a veu | no publicat | no publicat | elimina ASR i síntesi en sèrie; privadesa i cost |

Anada i tornada completada estimada del mode assistent (final de frase → primer àudio), **amb** els
encavalcaments B i C: final de l'ASR (0,5–1 s) + primer fragment de l'agent (cal mesurar) + primera
frase sintetitzada (0,1–0,3 s, est.), i en el cas d'un agent amb crides d'eines, el que se'n derivi. El
que es pot mesurar ara mateix són l'ASR i la síntesi; la contribució de l'agent cal mesurar-la amb la
ruta que faci servir l'usuari.

---

## 5. Recomanació per a DSH Mobile (A / B / C)

### A — Dictat incremental contra l'endpoint que ja existeix (cap canvi d'API)

Què cal fer: l'app envia finestres a `/v1/audio/transcriptions` i les concilia al client.

1. Un motor nou `WhisperServerEngine` que compleixi el mateix contracte que `AndroidSpeechEngine`
   (`onPartial(stable, unstable)`, `onFinal` i errors).
2. Estratègia de finestres: començar a 2 s i després passos d'**1 s** amb una finestra de **5 s**
   (màxim 15 s, i tancament de bloc quan s'arribi al màxim); `step < length` per superposar-les.
3. Prefix estable: aprofitar `mergePartial()` (`DictationText.kt#L106`) i la regla d'acord local (dues
   o tres passades). Conservar el pla B de `chooseFinalText`.
4. Abaratiment ràpid: enviar només àudio amb veu (detecció de veu lleugera al client o filtre al
   servidor) i mantenir una única connexió viva.
5. Reduir el silenci d'acabament a uns 600–800 ms quan el servidor faci detecció de veu; si no,
   mantenir 2 s com a màxim.

Cost: **de 2 a 4 dies**. Càlcul: es multiplica per (finestra / pas) = 5 a CPU per a un usuari; viable
amb GPU. Latència visada: parcial a ~2 s i final a ~1,5–2 s per sota de la xarxa local. **Amb `Relay`
no és la millor opció**, perquè cada passada paga una anada i tornada: amb passos d'1 s són deu
peticions per a deu segons de parla.

### B — Un canal en directe amb fragments al servidor DSH (base sòlida recomanada)

Què cal fer: aprofitar el que el harness ja té i convertir la crida `speech/transcribe` en un flux.

- Base: `packages/experimental/speech-to-text` (registre de proveïdors, preparació amb els passos
  `check`, `model`, `vad`, `verify` i `load`, i proves `host-local` o `cloud`) i
  `api-speech-to-text` (controlador remot amb espai de noms `speech`: `catalog` a `#L44`, `follow` **ja
  és en mode flux** a `#L53-L55`, `transcribe` d'una sola tacada amb WAV en base64 a `#L89`, i límits de
  4 MB i 120 s a `#L31-L32`).
- A `speech-to-text-sensevoice`: mantenir Silero (`acceptWaveform`, finestra de 512 mostres) i afegir un
  reconeixedor **de flux continu** (`OnlineRecognizer` de `sherpa-onnx`) que emeti paraules o fragments;
  deixar SenseVoice com a passada de refinament just quan acaba el torn, perquè qualitat i latència són
  coses diferents.
- Contracte nou: `speech/stream` (o enviament progressiu) amb esdeveniments
  `{type: "delta" | "stable" | "done"}`. El client Android ja sap consumir exactament això
  (`onPartial` i `onFinal`).
- Guany: **un sol canal** (no N peticions), àudio en trossos de 100 ms, i el servidor decideix el final
  de torn amb detecció de veu (ara 0,5 s i ajustable) en lloc dels 2–2,5 s de l'app.

Cost: **d'1 a 2 setmanes** (contracte, reconeixedor de flux continu i pantalla de preparació). Latència
visada: parcial per sota d'1 s i final per sota d'1 s a la xarxa local; amb `Relay` guanya perquè el
nombre de viatges es manté constant.

### C — Mode assistent amb flux superposat

Ordre d'implementació, del millor rendiment amb menys risc al contrari:

1. **Síntesi frase a frase** (encavalcament B) i reproducció progressiva (C): guany gran, cap risc per a
   la qualitat. Motor local al servidor (Piper o Kokoro) o la síntesi del telèfon; aprofitar el generador
   per frases de Kokoro.
2. **Final de torn amb detecció de veu** en lloc de temporitzador (ja fet a B).
3. **Especulatiu** (encavalcament A): raonar sobre el prefix estable, amb cancel·lació i **bloqueig de
   les eines** fins al text final.
4. **Tall per interrupció**: reproducció aturable i cancel·lació de la generació i de la síntesi.
5. Motor Moonshine o `sherpa-onnx` en flux continu al servidor (o Vosk al dispositiu) quan calgui una cua
   de menys de 200–500 ms.

### Taula resum

| Opció | Esforç | Canvi de contracte | Latència final (xarxa local, est.) | Riscos |
|---|---|---|---|---|
| A | 2–4 dies | cap | 1,5–2,5 s | càlcul ×5 a CPU, duplicats si l'acord local és fluix, pitjor amb `Relay` |
| B | 1–2 setmanes | `speech/stream` (intern) | 0,5–1 s | cal un model de flux continu amb català; feina de contracte |
| C | 2–4 setmanes acumulades | síntesi i cancel·lació | cua de 0,3–0,8 s + primer fragment + 0,1–0,3 s de síntesi | especulatiu amb eines, tall per interrupció, qualitat de la síntesi en català |

### Què mesurar abans de decidir

1. Anada i tornada real **a la xarxa local i amb `Relay`** des del telèfon (determina si A és acceptable).
2. Factor de temps real del servidor Whisper de l'usuari (`small` a 8 bits o `large-v3` amb GPU) per saber
   quantes passades per finestra es pot pagar.
3. Temps fins al primer fragment de l'agent DSH amb la ruta de l'usuari: sense aquest número, el
   pressupost del mode assistent és incomplet.
4. Qualitat en **català** de cada candidat (Whisper, Vosk i `sherpa-onnx`) amb tres o cinc mostres reals
   de dictat de l'app.

---

## 6. Referències

OpenAI (documentació consultada el 2026-12-10):

- Transcripció de veu (transcripció de fitxers, `stream`, enviament progressiu, `chunking_strategy`,
  models i retirades previstes): <https://developers.openai.com/api/docs/guides/speech-to-text>
- Transcripció en directe (sessió en temps real, fragments, `commit`, PCM a 24 kHz, detecció de veu al
  client): <https://developers.openai.com/api/docs/guides/realtime-transcription>
- Visió general de l'àudio i tria d'arquitectura (GPT-Live, sessió en temps real, assistents de veu en
  sèrie): <https://developers.openai.com/api/docs/guides/audio>

ASR en finestres i en flux continu:

- `whisper.cpp`: <https://github.com/ggml-org/whisper.cpp> (mode `stream` amb `--step` i `--length`, i
  `whisper-server` amb detecció de veu)
- Whisper-Streaming (UFAL), acord local i latència adaptativa (~3,3 s):
  <https://github.com/ufal/whisper_streaming> · article: <https://aclanthology.org/2023.ijcnlp-demo.3>
- `WhisperLive` (WebSocket i `--enable-rest`): <https://github.com/collabora/WhisperLive>
- `speaches` (servidor compatible amb OpenAI amb flux i transcripció en directe):
  <https://github.com/speaches-ai/speaches>
- `whisper-ctranslate2` (Softcatalà): <https://github.com/Softcatala/whisper-ctranslate2>
- `faster-whisper` (comparatives de factor temps real i Silero integrat):
  <https://github.com/SYSTRAN/faster-whisper>
- Silero VAD: <https://github.com/snakers4/silero-vad>

Models de flux continu i al dispositiu:

- Moonshine (taula de latències i comparació amb Whisper):
  <https://moonshine-voice.readthedocs.io/en/latest/moonshine-vs-whisper/> · mètrica de la prova:
  <https://moonshine-voice.readthedocs.io/en/latest/using/benchmarks/> ·
  <https://github.com/usefulsensors/moonshine>
- `sherpa-onnx`: <https://github.com/k2-fsa/sherpa-onnx>
- Vosk (fora de línia i amb flux continu, llista d'idiomes amb el català): <https://alphacephei.com/vosk/>
- Parakeet TDT 0.6B v2 de NVIDIA (taxes d'error, llicència i v3 multilingüe):
  <https://huggingface.co/nvidia/parakeet-tdt-0.6b-v2>

Síntesi de veu:

- Kokoro-82M (llicència Apache-2.0, generador per frases i preu de mercat):
  <https://huggingface.co/hexgrad/Kokoro-82M>
- Piper (síntesi local amb espeak-ng integrat; servidor que emet l'àudio a mesura que el genera):
  <https://github.com/OHF-Voice/piper1-gpl>

Codi propi citat:

- `app/src/main/java/com/labteto/dshmobile/ui/voice/AndroidSpeechEngine.kt#L84-L85`
- `app/src/main/java/com/labteto/dshmobile/ui/voice/DictationText.kt#L106` i `#L124`
- `app/src/main/java/com/labteto/dshmobile/ui/voice/DictationController.kt#L297` i `#L316`
- `app/src/main/java/com/labteto/dshmobile/ui/voice/DictationLanguage.kt#L28`
- harness: `packages/experimental/speech-to-text-sensevoice/src/inference.ts#L41-L52` i
  `src/config.ts#L67-L72`; `packages/experimental/api-speech-to-text/src/index.ts#L31-L32`, `#L44`,
  `#L53-L55`, `#L89`
