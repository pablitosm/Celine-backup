// Tries the mod on a real Fabric server: copies, commands, the clock and going back to a copy.
//   node test/server.mjs <server folder> <java> <jar of the mod>
// The folder is only for tests: its world is deleted. It needs eula.txt and a server.properties.
import http from "node:http";
import net from "node:net";
import {createHmac} from "node:crypto";
import {spawn, spawnSync} from "node:child_process";
import {copyFileSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync} from "node:fs";
const [dir, java, jar] = process.argv.slice(2);
const sleep = ms => new Promise(r => setTimeout(r, ms));
const WINDOWS = process.platform === "win32";
let failed = 0;
const is = (expected, got, what) => { const ok = expected === got; if (!ok) failed++; console.log(ok ? "  ok " : "FAIL ", what, ok ? "" : `(expected ${expected}, got ${got})`); };

// A web of our own, to see what the mod tells it.
const KEY = "k".repeat(64), sign = (...words) => createHmac("sha256", KEY).update(words.join(" ")).digest("hex");
let web, state;
const listener = net.createServer(s => {
  let got = "", theirs, trusted = false;
  s.on("error", () => {});
  s.on("data", d => {
    got += d;
    for (let end; (end = got.indexOf("\n")) >= 0; ) {
      const line = got.slice(0, end);
      got = got.slice(end + 1);
      if (!theirs) { theirs = line; s.write(`aa ${sign("celine", theirs, "aa")}\n`); }
      else if (!trusted) { trusted = line === sign("backup", "aa", theirs); if (trusted) web = s; else s.destroy(); }
      else if (line) state = JSON.parse(line);
    }
  });
}).listen(0, "127.0.0.1");
await new Promise(r => listener.on("listening", r));

// And another one for everybody, which the mod asks.
let told, orders = [], key, forgets = 0, links = 0;
const everybody = http.createServer((q, a) => {
  let body = "";
  q.on("data", d => body += d);
  q.on("end", () => {
    key = q.headers.authorization;
    if (q.url === "/backups/mod/link") { links++; return a.end(JSON.stringify({link: "ef".repeat(32)})); }
    if (body) told = JSON.parse(body);
    else if (forgets) { forgets--; told = null; }
    if (!told) { a.statusCode = 409; return a.end(); }
    a.end(JSON.stringify({commands: orders.splice(0), wait: 1}));
  });
}).listen(0, "127.0.0.1");
await new Promise(r => everybody.on("listening", r));

let server, log;
/** Waits until something is written in the console, from a point on. */
async function hears(text, from = 0, seconds = 40) {
  for (let i = 0; i < seconds * 10; i++) { if (log.slice(from).includes(text)) return true; await sleep(100); }
  return log.slice(from).includes(text);
}
async function start(...options) {
  log = "";
  const words = ["-Xmx1500M", ...options, "-jar", "fabric.jar", "nogui"];
  if (WINDOWS && options.length) {
    // From a .bat that goes on afterwards, as one that ends in "pause".
    writeFileSync(`${dir}/start-test.bat`, `@"${java.replaceAll("/", "\\")}" ${words.join(" ")}\r\n@ping -n 90 127.0.0.1 >nul\r\n`);
    server = spawn("cmd", ["/c", ".\\start-test.bat"], {cwd: dir});
  } else server = spawn(java, words, {cwd: dir});
  server.stdout.on("data", d => log += d);
  server.stderr.on("data", d => log += d);
  if (!await hears("Done (", 0, 60)) { console.log(log.slice(-3000)); server.kill(); process.exit(1); }
  await sleep(1000);
}
const ended = () => new Promise(r => server.exitCode !== null ? r() : server.on("exit", r));
/** Whether the port of the game answers. */
const answers = () => new Promise(r => { const s = net.connect(+readFileSync(`${dir}/server.properties`, "utf8").match(/^server-port=(\d+)/m)[1], "127.0.0.1", () => { s.destroy(); r(true); }); s.on("error", () => r(false)); });
async function type(command, answer) { const from = log.length; server.stdin.write(command + "\n"); return hears(answer, from, 20); }
const copies = () => existsSync(`${dir}/backups`) ? readdirSync(`${dir}/backups`).filter(f => f.endsWith(".zip")).sort() : [];

for (const f of readdirSync(dir)) if (/^(world.*|backups|other copies|taken|mods|config|logs)$/.test(f)) rmSync(`${dir}/${f}`, {recursive: true});
mkdirSync(`${dir}/mods`);
mkdirSync(`${dir}/config`);
copyFileSync(jar, `${dir}/mods/celine-backup.jar`);
writeFileSync(`${dir}/config/celine-panel.json`, JSON.stringify({address: `127.0.0.1:${listener.address().port}`, key: KEY}));
try {
  await start();
  const settings = () => JSON.parse(readFileSync(`${dir}/config/celine-backup.json`, "utf8"));
  await hears("They are kept in"); // the first step of the game
  is("minecraft:overworld,minecraft:the_end,minecraft:the_nether", Object.keys(settings().dimensions).join(), "the file is made with the dimensions");
  is(true, await type("backup", "A backup every 60 minutes if somebody plays"), "/backup says how it is");
  // The web for everybody: off until it is asked for.
  const file = `${dir}/config/celine-backup-web.json`, page = `http://127.0.0.1:${everybody.address().port}/backups`;
  is(true, await type("backup web off", "already off"), "the public web is off");
  is(false, existsSync(file) || !!key, "and has asked for nothing");
  writeFileSync(file, JSON.stringify({address: "http://example.com/backups", key: "ab".repeat(32)}));
  is(true, await type("backup web", "must start with https"), "its key only travels encrypted");
  writeFileSync(file, JSON.stringify({address: page, key: "ab".repeat(32)}));
  is(true, await type("backup web", `${page}#entrar=${"ef".repeat(32)}`), "/backup web gives a link");
  is("Bearer " + "ab".repeat(32), key, "with the key of the server");
  is("minecraft:overworld", told && Object.keys(told.settings.dimensions)[0], "and the web knows how the copies are");
  let here = log.length;
  orders = ["backup set keep 7", "stop"];
  is(true, await hears("From the web: backup set keep 7", here, 10), "it hears what is pressed there");
  await sleep(2500);
  is("7 false", `${told.settings.keep} ${log.slice(here).includes("Stopping")}`, "but only /backup");
  forgets = 1;
  await sleep(4000);
  is(7, told?.settings.keep, "it says everything again to a web that forgot");
  is(true, await type("backup web off", "The web is off"), "it can be turned off");
  await sleep(1500);
  key = null;
  await sleep(2500);
  is(true, key === null && !existsSync(file) && links === 1, "and asks no more");
  is(true, await type("backup set interval 2", "must be 0 or between"), "an interval that is too short");
  is(60, settings().intervalMinutes, "it does not change");
  is(true, await type("backup set dimension false the_nether", "Left out: minecraft:the_nether"), "a dimension is left out");
  await type("backup set keep 2", "2 backups");
  // Something to recognise later: a block in the map and a number in the data.
  await type("forceload add 0 0", "forceload");
  await sleep(1500);
  is(true, await type("setblock 1 100 1 minecraft:diamond_block", "Changed the block"), "a block is placed");
  is(true, await type("backup start con diamante", "Backup made:"), "a copy by hand");
  const [first] = copies();
  is(true, /_manual_con-diamante\.zip$/.test(first), `its name: ${first}`);
  is(true, await type("backup list", first), "it is in the list");
  const from = log.length;
  await type("setblock 1 100 1 minecraft:gold_block", "Changed the block");
  is(true, await type("save-all flush", "Saved the game"), "the game goes on saving");
  is(true, await type("backup delete ../eula.txt", "There is no backup called"), "no other file can be deleted");
  {
    await sleep(3000);
    is(first, state?.list?.[0]?.name, "the web sees it");
    is(false, state?.settings?.dimensions?.["minecraft:the_nether"], "and the settings");
    const at = log.length;
    web.write(JSON.stringify({command: "backup start"}) + "\n");
    is(true, await hears("Backup made:", at), "a copy from the web");
    await sleep(3000);
    is(2, state.list.length, "the web sees the new one");
    is(true, await type(`backup delete ${copies().at(-1)}`, "Deleted"), "it is deleted");
    web.write(JSON.stringify({command: "say hello"}) + "\n");
    await sleep(500);
    is(false, log.includes("hello"), "from there only /backup can be used");
  }
  is(false, /ERROR|Exception/.test(log.slice(from)), "without errors");
  is(true, await type(`backup set folder "${dir}/other copies"`, "The backups are kept in"), "another folder, with quotes and a space");
  is(true, await type("backup start", "Backup made:"), "a copy there");
  is(1, readdirSync(`${dir}/other copies`).filter(f => f.endsWith(".zip")).length, "it is there");
  is(true, await type("backup set folder world/copies", "cannot be inside of the world"), "not inside of the world");
  is(true, await type("backup set folder eula.txt", "Could not use eula.txt"), "not where there is a file");
  is(true, settings().folder.endsWith("/other copies"), "the one before stays");
  mkdirSync(`${dir}/taken`);
  writeFileSync(`${dir}/taken/.celine-backup`, process.cwd());
  is(true, await type("backup set folder taken", "is of another server"), "not the one of another server");
  is(true, await type("backup set folder backups", "The backups are kept in"), "back to the first");
  is(true, await type("backup set language es", "Una copia cada 60 minutos"), "it speaks Spanish");
  is(true, await type("backup delete nothing", "No hay ninguna copia que se llame nothing"), "also when something is wrong");
  is("es", settings().language, "it is written");
  is(true, await type("backup set language en", "A backup every 60"), "and English again");
  await type("backup list", first);
  writeFileSync(`${dir}/backups/2020-01-01_000000_auto.zip.part`, "half");
  server.stdin.write("stop\n");
  await ended();

  // With minutes of 100 ms: the clock, the limit and going back.
  writeFileSync(`${dir}/config/celine-backup.json`, JSON.stringify({...settings(), intervalMinutes: 30, onlyIfPlayed: false}));
  await start("-Dceline.backup.minute=100");
  for (let i = 0; i < 200 && copies().length < 3; i++) await sleep(100);
  await hears("Deleted the old", 0, 20);
  await type("backup set interval 0", "No automatic backups");
  await sleep(1500);
  is(false, existsSync(`${dir}/backups/2020-01-01_000000_auto.zip.part`), "half a copy from a crash is deleted");
  is(2, copies().filter(f => f.includes("_auto")).length, "two automatic copies stay");
  is(true, copies().includes(first), "the one by hand too");
  is(true, await type("execute if block 1 100 1 minecraft:gold_block", "Test passed"), "the world of now");
  writeFileSync(`${dir}/world/dimensions/minecraft/the_nether/mark.txt`, "now");
  is(true, await type(`backup restore ${first}`, WINDOWS ? "The server restarts in" : "The server closes in"), "going back");
  is(true, await type("backup cancel", "The world stays as it is"), "it can be stopped");
  is(false, existsSync(`${dir}/world.restoring`), "nothing is left");
  await sleep(300);
  is(true, await type(`backup restore ${first}`, "Closing"), "going back for real");
  if (WINDOWS) {
    // It starts by itself, and it still writes and reads where the old one did.
    await hears("Starting the server again");
    log = log.slice(log.lastIndexOf("Starting the server again"));
    for (let i = 0; i < 600 && !log.includes("Done ("); i++) await sleep(100);
    is(true, log.includes("Starting the server again") && log.includes("Done ("), "it starts by itself");
    await sleep(1000);
  } else { await ended(); await start(); }
  is(true, log.includes(`The world is now the one of ${first}`), "the world changes at the start");
  is(true, await type("execute if block 1 100 1 minecraft:diamond_block", "Test passed"), "the block is back");
  is(true, existsSync(`${dir}/world/dimensions/minecraft/the_nether/mark.txt`), "the dimension that was left out stays");
  is(1, readdirSync(dir).filter(f => f.startsWith("world-before-")).length, "the world before is kept");
  // Stopping in the middle of a copy.
  server.stdin.write("backup start\nstop\n");
  for (let i = 0; i < 300 && await answers(); i++) await sleep(100);
  if (!WINDOWS) await ended();
  await sleep(6000);
  is(false, await answers(), "/stop does not start it again");
  if (WINDOWS) spawn("taskkill", ["/T", "/F", "/PID", server.pid]);
  await ended();
  is(false, readdirSync(`${dir}/backups`).some(f => f.endsWith(".part")), "a copy cut by /stop leaves nothing");
  is(true, log.slice(log.indexOf("Stopping server")).includes("Saving chunks for level"), "and the world is saved");
  // A file with a mistake.
  writeFileSync(`${dir}/config/celine-backup.json`, "{oops");
  await start();
  is(true, await type("backup", "Wrong: celine-backup.json is not right"), "a mistake in the file is told");
  is("{oops", readFileSync(`${dir}/config/celine-backup.json`, "utf8"), "and the file is not touched");
  server.stdin.write("stop\n");
  await ended();
} finally {
  if (server.exitCode === null) WINDOWS ? spawnSync("taskkill", ["/T", "/F", "/PID", server.pid]) : server.kill();
}
console.log(failed ? `${failed} failed` : "All right");
process.exit(failed ? 1 : 0);
