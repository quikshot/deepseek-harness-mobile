#!/usr/bin/env node
// Imprimeix les traduccions `ca` del DSH web reaprofitables per a les claus d'un fitxer de l'app.
//   node tools/reuse-ca.mjs --file app/src/main/res/values/strings_models.xml
//   node tools/reuse-ca.mjs key1 key2 ...
// Sortida: clau \t exact|near(score) \t text-anglesos-mòbil \t text-ca-del-DSH
import fs from "node:fs";

const data = JSON.parse(fs.readFileSync(new URL("./overlap-result.json", import.meta.url), "utf8"));
const byKey = new Map();
for (const e of data.exact) byKey.set(e[0], { en: e[1], ca: e[4], kind: "exact" });
for (const e of data.near) if (!byKey.has(e[0])) byKey.set(e[0], { en: e[1], ca: e[4], kind: `near(${e[5].toFixed(2)})` });

const argv = process.argv.slice(2);
let keys;
if (argv[0] === "--file") {
  const src = fs.readFileSync(argv[1], "utf8");
  keys = [...src.matchAll(/<(?:string|plurals) name="([^"]+)"/g)].map((m) => m[1]);
} else {
  keys = argv;
}
for (const k of keys) {
  const v = byKey.get(k);
  if (v) console.log(`${k}\t${v.kind}\t${v.en}\t${v.ca}`);
}
