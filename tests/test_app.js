/* Pointeuse smoke tests: runs the real page in node with a fake phone, before any release.

    node pointeuse/tests/test_app.js                     tests android/app/src/main/assets/index.html
    node pointeuse/tests/test_app.js path/to/index.html  tests another build (web/site/index.html)

build_apk.py and build_web.py run this first and refuse to build or publish when it fails.
Why: Pointeuse 2.3 crashed at startup on every phone ("cannot access cloudCfg before
initialization"): save() runs while the page loads, before code further down exists.
Each scenario loads the page in a fresh context, exactly like a phone opening the app.
The server backup is tested against a fake server: never the real one (her real hours live there).
Exit code 0 = all good, 1 = at least one failure (the publish must not happen).
*/
const fs = require("fs");
const path = require("path");
const vm = require("vm");

const FILE = process.argv[2] || path.join(__dirname, "..", "android", "app", "src", "main", "assets", "index.html");
const HTML = fs.readFileSync(FILE, "utf8");
const SCRIPTS = [...HTML.matchAll(/<script>([\s\S]*?)<\/script>/g)].map(m => m[1]);
const NOW = Date.now(), H = 3600e3;
const today = (() => { const d = new Date(); return d.getFullYear() + "-" + String(d.getMonth() + 1).padStart(2, "0") + "-" + String(d.getDate()).padStart(2, "0"); })();

/* ---------- fake browser ---------- */
function element() {
  const own = {style: {}, dataset: {}, classList: {add() {}, remove() {}, toggle() {}, contains: () => false}, value: "", textContent: "", innerHTML: "", files: []};
  return new Proxy(own, {
    get: (t, k) => (k in t ? t[k] : typeof k === "symbol" ? undefined : function () { return element(); }),
    set: (t, k, v) => { t[k] = v; return true; },
  });
}
function load({data, native = true, play = false, cloud, server} = {}) {
  const els = {}, store = {}, calls = {saveData: 0, errors: []};
  if (data) store["pointeuse.v1"] = JSON.stringify(data);
  if (cloud) store["pointeuse.cloud"] = JSON.stringify(cloud);
  const ctx = {
    console, setTimeout: (f, ms) => (ms > 60e3 ? 0 : setTimeout(f, 0)), clearTimeout, setInterval: () => 0, clearInterval() {},
    performance, queueMicrotask, TextEncoder, TextDecoder, Intl,
    requestAnimationFrame: () => 0, cancelAnimationFrame() {}, confirm: () => true, alert() {}, print() {},
    innerWidth: 400, innerHeight: 800, scrollTo() {}, addEventListener() {}, removeEventListener() {},
    matchMedia: () => ({matches: false, addEventListener() {}}), caches: {}, URL, Blob: function () {}, FileReader: function () {},
    navigator: {serviceWorker: {register: () => Promise.resolve(), addEventListener() {}}, storage: {persist: () => Promise.resolve(true)}},
    localStorage: {getItem: k => (k in store ? store[k] : null), setItem: (k, v) => { store[k] = String(v); }, removeItem: k => { delete store[k]; }},
    document: {getElementById: id => (els[id] = els[id] || element()), querySelectorAll: () => [], querySelector: () => element(),
      createElement: () => element(), addEventListener() {}, body: element(), documentElement: element(), hidden: false, title: ""},
    fetch: async (url, opt = {}) => {
      if (!server) throw new Error("offline");
      const r = server(url, opt); return {status: r.status, json: async () => r.body};
    },
  };
  if (native) ctx.Native = new Proxy({}, {get: (t, k) => {
    if (k === "saveData") return () => { calls.saveData++; };
    if (k === "fromPlay") return () => play;
    if (k === "appVersion") return () => "test";
    if (k === "saveFile" || k === "sharePdf") return () => "Téléchargements/Pointeuse";
    return () => "";
  }});
  ctx.window = ctx; ctx.globalThis = ctx; ctx.self = ctx; ctx.location = {origin: "https://x", href: "https://x/"};
  vm.createContext(ctx);
  for (const s of SCRIPTS) vm.runInContext(s, ctx, {filename: path.basename(FILE)});
  const bootErr = els["boot-err"] && els["boot-err"].textContent;
  if (bootErr) throw new Error("boot-err affiché : " + bootErr);
  ctx.__els = els; ctx.__store = store; ctx.__calls = calls;
  return ctx;
}
const run = (ctx, code) => vm.runInContext(code, ctx);
const tick = () => new Promise(r => setTimeout(r, 10));
const someData = () => ({entries: [
  {id: "a", start: NOW - 2 * H, end: NOW - H, pauses: [], project: "p1"},
  {id: "b", start: NOW + 72 * H, end: NOW + 80 * H, pauses: [], project: "p1"},  // hours entered in advance
]});

/* ---------- scenarios ---------- */
const tests = [];
const test = (name, fn) => tests.push([name, fn]);
const must = (c, why) => { if (!c) throw new Error(why); };

test("démarrage Android avec des heures", () => { const c = load({data: someData()}); must(c.__calls.saveData >= 1, "saveData pas appelé au démarrage"); });
test("démarrage Android première installation", () => load({}));
test("démarrage Android avec sauvegarde serveur activée", () => load({data: someData(), cloud: {code: "TEST-TEST-TEST-TEST", dirty: true}}));
test("démarrage version Play", () => load({data: someData(), play: true}));
test("démarrage iPhone / web (sans Native)", () => load({data: someData(), native: false}));
test("chaque onglet s'affiche", () => { const c = load({data: someData()}); for (const v of ["home", "stats", "hist", "set", "home"]) run(c, `go("${v}")`); });
test("saisie d'une session", () => {
  const c = load({data: someData()}), e = c.__els;
  run(c, `go("home")`);
  e["f-d"].value = today; e["f-s"].value = "06:00"; e["f-e"].value = "07:00"; e["f-p"].value = "0"; e["f-n"].value = "";
  run(c, "addFromForm()");
  must(JSON.parse(c.__store["pointeuse.v1"]).entries.length === 3, "session non enregistrée");
});
test("remplir la semaine : jours vides seulement, annulable", () => {
  // week of 2 Nov 2026 (Monday), in the past: Tuesday already entered must stay as it is
  const tue = new Date(2026, 10, 3, 9, 30).getTime();
  const c = load({data: {entries: [{id: "t", start: tue, end: tue + 6.5 * H, pauses: [], project: "p1"}]}}), e = c.__els;
  run(c, `go("home"); setFormDate("2026-11-02")`);
  e["f-s"].value = "09:30"; e["f-e"].value = "17:30"; e["f-p"].value = "60"; e["f-n"].value = "";
  run(c, "askFillWeek(); fillWeek()");
  const es = JSON.parse(c.__store["pointeuse.v1"]).entries;
  must(es.length === 5, "attendu 4 jours ajoutés + mardi, trouvé " + es.length);
  must(es.find(x => x.id === "t").end === tue + 6.5 * H, "mardi déjà saisi modifié");
  const mon = es.find(x => x.id !== "t" && new Date(x.start).getDate() === 2);
  must(mon && new Date(mon.start).getHours() === 9 && mon.end - mon.start === 8 * H && mon.pauses[0].e - mon.pauses[0].s === H, "lundi mal rempli");
  must(run(c, "fillWeekDays().days.length") === 0, "un second remplissage ajouterait des jours");
  run(c, `document.getElementById("undo").onclick()`);
  must(JSON.parse(c.__store["pointeuse.v1"]).entries.length === 1, "ANNULER n'a pas tout retiré");
});
const day = (y, m, d, h1, m1, h2, m2, pauseMin = 60, kind) => { const s = new Date(y, m - 1, d, h1, m1).getTime(), e = new Date(y, m - 1, d, h2, m2).getTime();
  return Object.assign({id: "d" + y + m + d + h1, start: s, end: e, project: "p1", note: "", pauses: pauseMin ? [{s: s + 1, e: s + 1 + pauseMin * 60e3}] : []}, kind ? {kind} : {}); };
// her real week of 9 Nov 2026 (hours as in the server backup), 11/11 holiday not worked
const weekNov9 = kind => [day(2026, 11, 9, 9, 30, 17, 50), day(2026, 11, 10, 9, 30, 17, 30), day(2026, 11, 11, 9, 30, 17, 30, 60, kind),
  day(2026, 11, 12, 9, 30, 17, 50), day(2026, 11, 13, 9, 30, 17, 30), day(2026, 11, 14, 8, 0, 16, 30)];
test("jours fériés : calendrier (Pâques calculé)", () => {
  const c = load({});
  must(run(c, "ferieName('2026-04-06')") === "Lundi de Pâques", "lundi de Pâques 2026");
  must(run(c, "ferieName('2026-05-14')") === "Ascension", "Ascension 2026");
  must(run(c, "ferieName('2026-05-25')") === "Lundi de Pentecôte", "Pentecôte 2026");
  must(run(c, "ferieName('2027-03-29')") === "Lundi de Pâques", "lundi de Pâques 2027");
  must(run(c, "ferieName('2026-11-11')") === "Armistice" && run(c, "ferieName('2026-11-12')") === "", "fixes");
});
test("férié payé : hors heures sup, payé si veille et lendemain travaillés", () => {
  const ws = new Date(2026, 10, 9).getTime();
  const avant = load({data: {entries: weekNov9()}}), apres = load({data: {entries: weekNov9("ferie")}});
  const A = run(avant, `weekStats(${ws})`), B = run(apres, `weekStats(${ws})`);
  must(Math.abs(A.over / H - 43.1667 + 35) < 0.01, "avant : 8h10 de sup attendues, " + A.over / H);
  must(Math.abs(B.over / H - 1.1667) < 0.01, "férié encore compté en heures sup : " + B.over / H);
  must(B.total === A.total && B.money < A.money && B.money > A.money - 40, "salaire du férié faux");
  must(run(apres, "ferieStatus('2026-11-11').st") === "ok", "veille et lendemain travaillés : doit être payé");
  // Thursday 12 not worked: the holiday is not paid
  const sans = load({data: {entries: weekNov9("ferie").filter(e => new Date(e.start).getDate() !== 12)}});
  must(run(sans, "ferieStatus('2026-11-11').st") === "non", "lendemain non travaillé : ne doit pas être payé");
  must(run(sans, "dayStats('2026-11-11').work") === 0, "férié non payé compté");
});
test("férié déjà saisi en heures normales : question puis conversion", () => {
  const c = load({data: {entries: weekNov9()}});
  must(run(c, "ferieQuestion().length") === 1, "pas de question pour le 11/11");
  run(c, "ferieAnswer('2026-11-11', true)");
  const e = JSON.parse(c.__store["pointeuse.v1"]).entries.find(x => new Date(x.start).getDate() === 11);
  must(e.kind === "ferie", "11/11 pas converti");
  must(e.end - e.start === 7 * H && !e.pauses.length, "heures du férié changées à la conversion : " + (e.end - e.start) / H);
  must(run(c, "ferieQuestion().length") === 0, "question reposée");
  const w = load({data: {entries: weekNov9()}});
  run(w, "ferieAnswer('2026-11-11', false)");
  must(run(w, "ferieQuestion().length") === 0 && JSON.parse(w.__store["pointeuse.v1"]).ferieOk.includes("2026-11-11"), "réponse Travaillé pas retenue");
});
test("1er mai travaillé payé double", () => {
  const ws = new Date(2026, 3, 27).getTime();
  const may = load({data: {entries: [day(2026, 5, 1, 9, 0, 17, 0)]}}), apr = load({data: {entries: [day(2026, 4, 30, 9, 0, 17, 0)]}});
  const a = run(may, `weekStats(${ws}).money`), b = run(apr, `weekStats(${ws}).money`), prime = 2;
  must(Math.abs((a - prime) - 2 * (b - prime)) < 0.01, "1er mai pas doublé : " + a + " / " + b);
});
test("remplir la semaine : le férié devient férié payé", () => {
  const c = load({}), e = c.__els;
  run(c, `go("home"); setFormDate("2026-11-09")`);
  e["f-s"].value = "09:30"; e["f-e"].value = "17:30"; e["f-p"].value = "60"; e["f-n"].value = "";
  run(c, "fillWeek()");
  const es = JSON.parse(c.__store["pointeuse.v1"]).entries;
  must(es.length === 5, "5 jours attendus, " + es.length);
  must(es.filter(x => x.kind === "ferie").length === 1 && new Date(es.find(x => x.kind === "ferie").start).getDate() === 11, "11/11 pas en férié payé");
  for (const v of ["home", "stats", "hist", "set"]) run(c, `go("${v}")`);
  run(c, `hSel = "2026-11-11"; hMo = 0; renderHist()`);
});
test("l'accueil revient sur aujourd'hui le lendemain", () => {
  const c = load({data: someData()});
  run(c, `formDate = "2000-01-03"; formDay = "2000-01-02"; renderHome()`);
  must(run(c, "formDate") === today, "accueil resté sur un autre jour");
  run(c, `formDate = "2000-01-03"; renderHome()`);
  must(run(c, "formDate") === "2000-01-03", "date choisie perdue pendant la saisie");
});
test("sauvegarde serveur : envoi, refus d'écraser par un téléphone vide, récupération", async () => {
  let kept = null;
  const server = (url, opt) => {
    if (opt.headers.Authorization !== "Bearer TEST-TEST-TEST-TEST") return {status: 403, body: {error: "Code refusé"}};
    if (opt.method === "PUT") {
      const d = JSON.parse(opt.body);
      if (kept && kept.n && !d.entries.length) return {status: 409, body: {n: kept.n, at: 1}};
      kept = {at: 1, n: d.entries.length, data: d}; return {status: 200, body: {at: 1, n: kept.n}};
    }
    if (url.includes("/list")) return {status: 200, body: {days: [{day: today, at: 1, n: kept.n}]}};
    return kept ? {status: 200, body: kept} : {status: 404, body: {}};
  };
  const c = load({data: someData(), cloud: {code: "TEST-TEST-TEST-TEST"}, server});
  await run(c, "cloudPush(true)"); must(kept && kept.n === 2, "envoi manuel raté");
  run(c, "save()"); must(run(c, "cloudCfg.dirty") === true, "une saisie ne programme pas d'envoi");
  await tick(); await tick(); must(run(c, "cloudCfg.dirty") === false, "envoi automatique raté");
  const empty = load({cloud: {code: "TEST-TEST-TEST-TEST", dirty: true}, server});
  await run(empty, "cloudPush(true)"); must(kept.n === 2, "un téléphone vide a écrasé la sauvegarde");
  await run(empty, `cloudGet("${today}")`); must(run(empty, "D.entries.length") === 2, "récupération ratée");
  const wrong = load({data: someData(), cloud: {code: "AUTRE-CODE"}, server});
  await run(wrong, "cloudPush(true)"); must(/refus/i.test(run(wrong, "cloudCfg.err")), "mauvais code pas signalé");
});
test("sans réseau : rien ne plante, l'envoi reste en attente", async () => {
  const c = load({data: someData(), cloud: {code: "TEST-TEST-TEST-TEST"}});
  run(c, "save()"); await tick(); await tick();
  must(run(c, "cloudCfg.dirty") === true, "l'envoi en attente a été perdu");
});

(async () => {
  let failed = 0;
  console.log("Tests Pointeuse : " + FILE);
  for (const [name, fn] of tests) {
    try { await fn(); console.log("  OK     " + name); }
    catch (e) { failed++; console.log("  ECHEC  " + name + "\n         " + String(e && e.stack || e).split("\n").slice(0, 3).join("\n         ")); }
  }
  console.log(failed ? `${failed} test(s) en échec : NE PAS publier.` : `Tous les tests passent (${tests.length}).`);
  process.exit(failed ? 1 : 0);
})();
