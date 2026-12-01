# Brief pels lots de traducció `ca` — DSH Mobile

Feina: traduir els fitxers d'etiquetes que s'indicin de l'anglès al català, creant els
mateixos fitxers sota `app/src/main/res/values-ca/` (el directori pot no existir encara;
crea'l). Treballes al repositori `/home/quikshot/projectes/deepseek-harness-mobile`.

## Ordre d'autoritats (no negociable)

1. **Glossari vinculant**: llegeix **sencer** `~/.dsh/skills/dsh-traduccio-ca/references/glossari-dsh.md`
   abans d'escriure res. Mana sobre qualsevol altra font (termes com connector=plugin,
   indicació=prompt, amfitrió=host, camí≠ruta, fitxer≠arxiu, sessió, torn, pas, eina,
   subagent, xat, proves…). Els exemples de la taula són lligams: si una cadena encaixa amb
   un exemple (`No s'ha pogut carregar l'habilitat.`, `Voleu aturar i arxivar aquesta sessió?`,
   `Torna-ho a provar`), copia'n la formulació.
2. **Reaprofitament DSH**: executa `node tools/reuse-ca.mjs --file <el-teu-fitxer-en>`
   per veure quines claus ja tenen text `ca` del DSH web (mateix producte).
   - `exact` → reutilitza el text directament (verifica abans que els marcadors coincideixin;
     si el text porta marcadors diferents dels de la cadena mòbil, adapta'ls).
   - `near(score)` → el text en anglès difereix lleugerament; adapta el `ca` a la diferència.
   - Per anti-sinonímia, tria els mateixos termes per a conceptes iguals encara que la frase
     sigui nova.
3. **Guia Softcatalà** (`~/.dsh/skills/dsh-traduccio-ca/references/softcatala/`): consulta
   l'apartat que calgui (elipsi, apòstrofs, veus, errors, registres). Criteris ja resolts:
   - Botons i ordres: **imperatiu de 2a singular** (`Desa`, `Obre`, `Cancel·la`, `Suprimeix`).
   - L'app es dirigeix a l'usuari en **2a plural (vostè)**: `Segur que voleu…?`,
     `Torneu-ho a provar més tard.`; sense pronom `vós` explícit.
   - Errors: plantilla `S'ha produït un error en ….` / `No s'ha pogut ….`.
   - **Mai guions emdash (—)** al text en pantalla: fes comes, dos punts o parèntesis.
   - Cometjos per anomenar elements de la UI o termes: **«com aquests»** (el corpus DSH `ca`
     els usa); cometjos angulars, no rectes.
   - Pregunta: només `?` final (sense `¿`). Mantén exacta la puntuació final de l'anglès
     (punts on els hagi,sense on no n'hi hagi).
   - Interpunct obligatori: `l·l` (`instal·lar`, `cancel·lar`, `col·lapsar`→`replegar`).

## Regles tècniques (Android XML) — les trenca el CI

- **Claus**: copia **totes** les claus del fitxer base `values/` en **el mateix ordre** i amb
  el mateix nom. No tradueixis ni copiïs les que tenen `translatable="false"` (si n'hi ha).
- **Capçalera i comments**: copia la declaració XML i l'arrel exactes; els comentaris
  (`<!-- … -->` / `//`) es mantenen **en anglès** sense traduir (convenció del repositori).
- **Atributs**: conserva aquests mateixos atributs que tingui cada etiqueta
  (`formatted="false"`, `tools:ignore`, `name`, …).
- **Plurals**: `<plurals>` amb només `quantity="one"` i `quantity="other"` (l'anglès només
  en fa servir aquests dos; el català tampoc no en necessita més). `one` = singular.
- **Marcadors de dades**: el conjunt de `%1$s`, `%1$d`, `%d`, `%s` ha de ser **idèntic** al de
  la cadena anglesa i en el **mateix ordre** (hi ha proves que comparen la llista ordenada).
  No reordonis ni inventis marcadors; si el català demanaria un altre ordre, reformula la
  frase per mantenir l'ordre. `%%` = signe de percentatge literal.
- **Apòstrofs**: escapa **tots** els apòstrofs literals amb `\'` (obligatori a Android; el
  català n'és ple: `l\'acció`, `d\'error`, `s\'està`, `\'és`). Exemple correcte:
  `<string name="x">No s\'ha pogut obrir el fitxer.</string>`
- **Ampersands i entitats**: `&` → `&amp;` (o conserva les entitats `&#160;` etc. on l'anglès
  ja les faci servir); `\n` es manté `\n`.
- **Etiquetes HTML dins la cadena** (`<b>`, `<i>`, `<u>`): conserva-les idèntiques i tradueix
  només el contingut.
- **No es tradueix**: noms propis i de producte (`DeepSeek`, `DSH`, `DSH Mobile`, `Harness`,
  `Cordis`, `Relay` quan sigui nom, `Markdown`, `JSON`, `API`, `QR`, `MCP`, `TalkBack`,
  `Termux`, noms de models i de connectors), comandes amb barra (`/model`), ids, rutes, URLs,
  text dins de barres inverses o blocs de codi, i la paraula **harness** en minúscula
  (glossari: sense traduir, «bastida» només a documentació).
- **Espais insensibles a la mida**: `&#160;` a `plugins_count_on` — si el teu fitxer conté
  aquesta clau, el text no pot portar cap espai normal i ha d'usar `&#160;` entre mots
  (com `values-es`: `%1$d&#160;de&#160;%2$d&#160;activats` → per a `ca`:
  `%1$d&#160;de&#160;%2$d&#160;activats`).
- Fitxer final: **exactament un** salt de línia final; codificació UTF-8.

## To i registre

- Llegeix el fitxer `values-es` (i si ajuda, `values-fr`) del mateix nom com a referència de
  to i estructura; el català ha de sonar natural, sense calcs del castellà, i el glossari mana
  (`desa`, no `guarda`; `suprimeix` per a Delete, `elimina` per a remove).
- Etiquetes d'estat: participi sol, sense article (`Connectat`, `Desconnectat`, `En espera`).
- Prograssos: `S'està carregant…` (perífrasi, mai gerundi sol); elipsis amb `…` (caràcter
  únic U+2026) quan l'anglès en tingui.

## Què has de fer, pas a pas

1. Llegeix el glossari sencer (punt 1).
2. Executa l'helper de reaprofitament per al teu fitxer i guarda'n les coincidències.
3. Llegeix `app/src/main/res/values/<fitxer>` sencer i, si cal, el d'`values-es`.
4. Escriu `app/src/main/res/values-ca/<fitxer>` complet (totes les claus, ordre idèntic).
5. Auto-revisió abans d'acabar: recompta les claus (han de coincidir amb l'anglès, fora les
   `translatable="false"`); verifica marcadors per a cada cadena amb marcadors; cerca
   apòstrofs sense escapar (`grep -n "[^\\\\]'" el-teu-fitxer` no hauria de donar res dins de
   textos); cerca emdash (`grep -n "—" el-teu-fitxer` ha de ser buit).
6. **No** executis gradle ni toquis cap altre fitxer del repositori.
7. Al missatge final, informa: nombre de claus escrites, coincidències exactes/near
   reutilitzades, i qualsevol terme nou quallat (per afegir-lo al glossari) o dubte.

## Termes unificats pel lead (vinculants per a tots els lots)

El primer lot (strings.xml 1a meitat) ja ha quallat aquests termes; usa'ls igual:

- `Tap` → **Toqueu** (app tàctil; mai «feu clic», ni en text reaprofitat del corpus).
- `OK` → **D'acord** · `About` → **Quant a** · `release` → **publicació**.
- `Completions` (canal de notificacions) → **Finalitzacions** (concordança amb «Sessió
  finalitzada»; els participis segueixen dient «completat»).
- `Needs you` / `Needs your action` → **Cal la vostra acció**.
- `Helpful` / `Not helpful` → **Útil** / **No és útil**.
- `Work steps` → **Passos de l'activitat**; densitats → **Compacte / Estàndard / Detallat /
  Molt detallat** (mai «Totalment desplegat» ni «Comprimir» per a densitats).
- `Killed` (feina) → **Aturada** · `Session finished` → **Sessió finalitzada** ·
  `Review requested` → **Revisió sol·licitada** · `Home %1$s` → **Carpeta personal %1$s** ·
  `Single run` → **Execució única** · `Can continue` → **Continuable**.
- `permission_preset` → **Permisos** (es manté el corpus).
- Botons: imperatiu encara que el corpus tingui el participi d'estat (`Connecta`,
  `Desconnecta`, `Interromp`); estats: participi (`Connectat`, `Desconnectat`, `Interromput`).
- El gènere/nombre del participi concorda amb el referent mòbil real, no amb el corpus
  (`presets_system` → Integrada; `workflow_completed` → Completat; `plugins_enabled` → Activat).
- Estats `Expanded`/`Collapsed` → **Expandit/Replegat** (masculí per defecte; el corpus web
  «Amplia/Recolgeix» és per a les accions i no s'aplica a estats).
- Llista d'opcions `settings` → **paràmetres** (glossari §52: cada opció és un paràmetre;
  només el títol de secció és «Configuració»).
- Interruptors/caixes: imperatiu 2a singular segons el glossari §2.1 (`Inicia…`, `Mantén…`,
  `Instal·la…`, `Avisa'm…`), encara que `es` faci servir infinitiu.
- `runtime` → **entorn d'execució** · `metered connection` → **connexió amb límit de dades** ·
  `child process` → **procés fill** · `Developer options` → **Opcions per a desenvolupadors** ·
  `Needs a look` → **Cal una revisió**.
- `anyway` → **igualment** (botons i preguntes: «Descarrega-la igualment»; mai «de totes
  maneres»).
- `download` (nom) → **baixada**; verb → **descarregar**. `checksum` → **suma de verificació**.
- `tool call` → **crida d'eina** (pl. **crides d'eina**; el plural del complement del corpus
  web «crides d'eines» NO s'aplica: el glossari mana).
- `test build` → **versió de prova** · `whats new` → **Novetats** · `haptics` → **efectes
  hàptics**, `light strength` → **Suau** (mai «Clar», que és el tema).
- `exchange rate` → **tipus de canvi** · `helper model` → **model assistent** ·
  `read-only` → **només de lectura**.
- `add-on` → **complement(s)** (distincte de *connector*; mai «extra»). `publisher` (de
  paquets) → **publicador**. `archive` (comprimit) → **fitxer comprimit** (el verb *arxivar*
  queda per a sessions). `notebook` → **notebook**. `zoom in/out` → **apropa/allunya**.
- `Cut short` → **Tallat** (per distingir d'`Interrupted` → **Interromput**).
- `cached tokens` → **tokens de cau** (`Cached input tokens` → **tokens d'entrada de cau**).
