// Joins a real server as a player and looks at the bar it is shown while the world is copied.
//   node test/bar.mjs <server folder> <java> <jar of the mod>
// The folder is only for tests: its world is deleted. In its server.properties: online-mode=false and
// network-compression-threshold=-1. The numbers of the packets are those of Minecraft 26.4.1.
import net from "node:net";
import {randomFillSync} from "node:crypto";
import {spawn} from "node:child_process";
import {appendFileSync, copyFileSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync} from "node:fs";
const [dir, java, jar] = process.argv.slice(2);
const sleep = ms => new Promise(r => setTimeout(r, ms));
const until = async (what, seconds = 30) => { for (let i = 0; i < seconds * 20 && !what(); i++) await sleep(50); return !!what(); };
let failed = 0;
const is = (expected, got, what) => { const ok = expected === got; if (!ok) failed++; console.log(ok ? "  ok " : "FAIL ", what, ok ? "" : `(expected ${expected}, got ${got})`); };

for (const f of readdirSync(dir)) if (/^(world.*|backups|mods|config|logs|ops\.json)$/.test(f)) rmSync(`${dir}/${f}`, {recursive: true});
for (const f of ["mods", "config"]) mkdirSync(`${dir}/${f}`);
copyFileSync(jar, `${dir}/mods/celine-backup.jar`);
const port = +readFileSync(`${dir}/server.properties`, "utf8").match(/^server-port=(\d+)/m)[1];
let log = "";
const server = spawn(java, ["-Xmx1500M", "-Dceline.backup.minute=12000", "-jar", "fabric.jar", "nogui"], {cwd: dir});
server.stdout.on("data", d => log += d);
server.stderr.on("data", d => log += d);
const type = async (command, answer) => { const from = log.length; server.stdin.write(command + "\n"); return until(() => log.slice(from).includes(answer)); };

const int = n => { const out = []; do { out.push(n & 127 | (n > 127 ? 128 : 0)); n >>>= 7; } while (n); return Buffer.from(out); };
const text = s => Buffer.concat([int(Buffer.byteLength(s)), Buffer.from(s)]);
/** What the player sees: its bars, and everything that has happened to them. */
function join(name) {
  const s = net.connect(port, "127.0.0.1"), me = {bars: new Map(), seen: [], in: false, gone: ""};
  const send = (id, ...parts) => { const body = Buffer.concat([int(id), ...parts]); s.write(Buffer.concat([int(body.length), body])); };
  let got = Buffer.alloc(0), phase = "login";
  s.on("error", () => {});
  s.on("close", () => me.gone ||= "closed");
  s.on("data", d => {
    got = Buffer.concat([got, d]);
    for (;;) {
      let at = 0;
      const number = b => { let n = 0, shift = 0, x; do { if (at >= b.length) return -1; x = b[at++]; n |= (x & 127) << shift; shift += 7; } while (x & 128); return n; };
      const size = number(got);
      if (size < 0 || got.length < at + size) return;
      const p = got.subarray(at, at + size);
      got = got.subarray(at + size);
      at = 0;
      const id = number(p), rest = p.subarray(at);
      if (phase === "login") {
        if (id === 6) send(5);
        else if (id === 2) { send(3); phase = "configuration"; send(0, text("en_us"), Buffer.from([4, 0, 1, 127, 1, 0, 1, 0])); }
        else if (id === 0) me.gone = String(rest);
      } else if (phase === "configuration") {
        if (id === 15) send(7, rest); // it knows the same packs
        else if (id === 4) send(4, rest);
        else if (id === 5) send(5, rest);
        else if (id === 3) { send(3); phase = "play"; }
        else if (id === 2) me.gone = String(rest);
      } else if (id === 46) send(28, rest);
      else if (id === 74) { const n = number(p); send(0, int(n), p.subarray(at, at + 24), p.subarray(-12, -4)); send(44); me.in = true; }
      else if (id === 12) send(11, Buffer.from([0x41, 0x80, 0, 0]));
      else if (id === 33) me.gone = String(rest);
      else if (id === 10) {
        const uuid = p.toString("hex", at, at += 16), what = number(p), bar = me.bars.get(uuid) || {};
        const named = () => { const long = p.readUInt16BE(at + 1); bar.name = p.toString("utf8", at + 3, at += 3 + long); };
        if (what === 0) { named(); bar.progress = p.readFloatBE(at); at += 4; bar.color = number(p); me.bars.set(uuid, bar); }
        if (what === 1) me.bars.delete(uuid);
        if (what === 2) bar.progress = p.readFloatBE(at);
        if (what === 3) named();
        if (what === 4) bar.color = number(p);
        me.seen.push({what, ...bar});
      }
    }
  });
  send(0, int(779), text("127.0.0.1"), Buffer.from([port >> 8, port & 255]), int(2));
  send(0, text(name), Buffer.alloc(16, name));
  me.leave = () => s.destroy();
  return me;
}

try {
  if (!await until(() => log.includes("They are kept in"), 60)) throw new Error("it does not start");
  // Something big, so that there is time to look.
  const some = randomFillSync(Buffer.alloc(50e6));
  mkdirSync(`${dir}/world/data`, {recursive: true});
  for (let i = 0; i < 5; i++) appendFileSync(`${dir}/world/data/big.bin`, some);
  const me = join("Ann");
  is(true, await until(() => me.in || me.gone), "a player joins");
  if (!me.in) throw new Error(me.gone || log.slice(-1500));
  is(0, me.bars.size, "there is no bar while nothing is done");
  is(true, await type("backup start", "Backup made:"), "a backup");
  await until(() => !me.bars.size, 5);
  const names = me.seen.filter(e => e.what === 0 || e.what === 3).map(e => e.name), parts = me.seen.filter(e => e.what === 0 || e.what === 2).map(e => e.progress);
  console.log("      ", names.join(" | "));
  is(true, names.length > 3 && names.every(n => /^Backing up the world: \d+%$/.test(n)), "the bar says what it does");
  is(true, parts.length > 3 && parts.every((p, i) => p >= 0 && p <= 1 && (!i || p > parts[i - 1])), "and it only grows");
  is(1, me.seen.filter(e => e.what === 0).length, "it is one bar");
  is(0, me.bars.size, "at the end it goes away");
  is(3, me.seen[0].color, "green");

  await type("backup set bar operators", "Progress bar: operators");
  me.seen.length = 0;
  let from = log.length;
  server.stdin.write("backup start\n");
  await sleep(1000);
  is(0, me.seen.length, "only for operators: the others do not see it");
  server.stdin.write("op Ann\n");
  is(true, await until(() => me.bars.size === 1, 4), "an operator does");
  const late = join("Bob");
  await until(() => late.in, 5);
  await type("backup set bar everyone", "Progress bar: everyone");
  is(true, await until(() => late.bars.size === 1, 3) || log.slice(from).includes("Backup made:") && "too late", "someone who joins in the middle sees it");
  late.leave();
  await until(() => log.slice(from).includes("Backup made:"));
  await until(() => !me.bars.size, 3);

  me.seen.length = 0;
  await type("backup set bar nobody", "Progress bar: nobody");
  is(true, await type("backup start", "Backup made:"), "another one");
  is(0, me.seen.length, "for nobody");
  await type("backup set bar everyone", "Progress bar: everyone");
  await type("backup set language es", "Barra de progreso: todos");
  const zip = readdirSync(`${dir}/backups`).filter(f => f.endsWith(".zip")).sort()[0];
  is(true, await type(`backup restore ${zip}`, "El servidor se "), "going back");
  is(true, await until(() => [...me.bars.values()].some(b => /^El servidor se (reinicia|cierra) en \d s$/.test(b.name) && b.color === 2), 5), "it counts down, in red and in Spanish");
  is(true, me.seen.some(e => /^Abriendo la copia: \d+%$/.test(e.name)), "before that, how the backup opens");
  await type("backup cancel", "El mundo se queda como está");
  is(true, await until(() => !me.bars.size, 3), "it goes away if it is cancelled");
  is(false, /ERROR|Exception/.test(log), "without errors");
} catch (e) {
  failed++;
  console.log("FAIL ", e.message);
} finally {
  server.stdin.write("stop\n");
  await until(() => server.exitCode !== null, 40);
  server.kill();
  rmSync(`${dir}/world`, {recursive: true, force: true});
  rmSync(`${dir}/backups`, {recursive: true, force: true});
}
if (failed) writeFileSync(`${dir}/bar.log`, log);
console.log(failed ? `${failed} failed` : "All right");
process.exit(failed ? 1 : 0);
