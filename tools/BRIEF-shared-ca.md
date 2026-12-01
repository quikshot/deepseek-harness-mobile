# Brief per als lots de la cua compartida (sharedUi) — català

La cua compartida (`sharedUi/`) llegeix 667 claus que no són als recursos Android: ja
viuen a `sharedUi/src/commonMain/composeResources/values/strings.xml` (anglès). El català
d'aquestes claus va a `sharedUi/src/commonMain/composeResources/values-ca/strings.xml`
(l' escriurà el lead ajuntant els shards; vosaltres escriviu cada un el seu shard).

## Diferències amb l'XML d'Android (IMPORTANT)

- **Apòstrofs SENSE barra inversa**: `Don't allow` → `No permetis` / `No s'ha pogut…`.
  Compose no llegeix `\'`; l'escapament `\'` és només d'Android. El text del corpus web
  (`reuse-ca.mjs`) i dels fitxers `values-ca/` de l'app (traient-ne les `\`) és reaprofitable
  tal com està.
- **Plurals**: només les formes `one` i `other`, i el marcador **sempre numerat** `%1$d`
  (mai `%d` sol): `<item quantity="one">%1$d fitxer</item>`.
- La resta d'entitats i marques es conserven igual que a l'anglès: `&amp;`, `«»`, `…`,
  `\n`, `%1$s`, `%2$d`, `%%`.
- Format de cada línia: 4 espais d'indentat, `<string name="clau">text</string>`; cap
  atribut `translatable`; cap comentari; comença amb `<?xml version="1.0" encoding="utf-8"?>`
  i `<resources>`, acaba amb `</resources>` i un sol salt de línia.
- **No tradueixis res que no sigui a la teva llista** (altre agent fa l'altra meitat; el
  lead fusiona). Ordre alfabètica dins el teu shard.

## Deontologia de la traducció

1. Llegeix sencer `tools/BRIEF-lots-ca.md` (regles de to, registre i la secció
   «## Termes unificats pel lead (vinculants per a tots els lots)»).
2. Llegeix sencer `~/.dsh/skills/dsh-traduccio-ca/references/glossari-dsh.md`.
3. Text anglès de cada clau: a `sharedUi/src/commonMain/composeResources/values/strings.xml`.
4. **Coherència amb l'app**: moltes frases d'aquesta cua coincideixen literalment amb
   frases ja traduïdes a `app/src/main/res/values-ca/*.xml`. Abans d'inventar, fes
   `grep` de fragments anglesos a l'English i recupera el català corresponent (traient les
   `\` d'Android). Exemple: «Copy command» ja és «Copia l\'ordre» → aquí `Copia l'ordre`.
5. El que no sigui idèntic, tradueix-lo amb el mateix criteri que l'app (glossari + termes
   unificats). Pots usar `node tools/reuse-ca.mjs --file <qualsevol_fitxer_app_similar>`
   com a diccionari d'ajuda.

## Validació (abans d'informar)

- `python3 -c "import xml.etree.ElementTree as ET; ET.parse('EIS_MEU_SHARD')"` ha de passar.
- Totes les claus (i plurals) de la teva llista `tools/shared-ca-A.txt` / `-B.txt` són al
  shard, exactament una vegada cadascuna, i no n'hi ha cap de fora.
- Marcadors `%N$s`/`%N$d`/`%%` idèntics i en el mateix ordre que a l'anglès clau per clau.
- Cap seqüència `\'` al shard. Cap guió llarg `—`. Els plurals, només `one`+`other` amb `%1$d`.
- Un únic salt de línia al final del fitxer.

No executis gradle ni git. No toquis cap altre fitxer del repositori.
