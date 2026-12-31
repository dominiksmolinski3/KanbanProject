import { execFileSync, spawn } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import path from 'node:path';
import readline from 'node:readline';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { parseArgs } from 'node:util';

const { values: options } = parseArgs({
  options: {
    suite: { type: 'string', default: 'hybrid' },
    seed: { type: 'string', default: '1' },
    steps: { type: 'string', default: '12' },
    'no-grease': { type: 'boolean', default: false },
  },
});
const SUITES = { classic: 0x0001, hybrid: 0x0010 };
if (!(options.suite in SUITES)) throw new Error(`--suite is one of ${Object.keys(SUITES).join(', ')}`);

const RUST = 'mirror.gcr.io/library/rust:1-slim-trixie@sha256:80ef3a39857119e38e07dec5b547e64e0834a0454a94786fd3b4addf82d18f97';
const TARGET = 'kanban-openmls-interop-target';
const REGISTRY = 'kanban-openmls-interop-cargo';
const MAX_MEMBERS = 9;

const here = path.dirname(fileURLToPath(import.meta.url));
const frontend = path.join(here, '..', '..', 'frontend');
const environment = { ...process.env, MSYS_NO_PATHCONV: '1' };

async function loadClient() {
  const { rolldown } = await import(pathToFileURL(createRequire(path.join(frontend, 'package.json')).resolve('rolldown')));
  const bundle = await rolldown({
    input: path.join(here, 'client.ts'),
    platform: 'node',
    resolve: { modules: [path.join(frontend, 'node_modules')] },
    plugins: [{
      name: 'swap-ts-mls',
      resolveId(id, importer) {
        if (id === 'real-ts-mls') return this.resolve('ts-mls', importer, { skipSelf: true });
        return id === 'ts-mls' && !importer.endsWith('draftSuite.ts') ? path.join(here, 'tsMls.ts') : null;
      },
    }],
  });
  const dir = mkdtempSync(path.join(tmpdir(), 'openmls-interop-'));
  try {
    await bundle.write({ dir, format: 'esm', entryFileNames: 'client.mjs' });
    process.env.INTEROP_SUITE = options.suite;
    return await import(pathToFileURL(path.join(dir, 'client.mjs')));
  } finally {
    await bundle.close();
    rmSync(dir, { recursive: true, force: true });
  }
}

function buildPeer() {
  execFileSync('docker', ['run', '--rm', '-v', `${path.join(here, 'peer')}:/peer:ro`, '-v', `${TARGET}:/target`,
    '-v', `${REGISTRY}:/usr/local/cargo/registry`, '-w', '/peer', RUST,
    'cargo', 'build', '--release', '--locked', '--target-dir', '/target'], { stdio: 'inherit', env: environment });
}

function startPeer() {
  const child = spawn('docker', ['run', '-i', '--rm', '--network', 'none', '-v', `${TARGET}:/target:ro`, RUST,
    '/target/release/peer', String(SUITES[options.suite])], { stdio: ['pipe', 'pipe', 'inherit'], env: environment });
  const waiting = [];
  readline.createInterface({ input: child.stdout }).on('line', (line) => waiting.shift()(line));
  child.on('exit', (code) => waiting.splice(0).forEach((reply) => reply(`error the peer exited with ${code}`)));
  return {
    ask: (...words) => new Promise((resolve, reject) => {
      waiting.push((line) => line.startsWith('ok ') ? resolve(line.slice(3)) : reject(new Error(`OpenMLS ${words[1]}: ${line}`)));
      child.stdin.write(`${words.join(' ')}\n`);
    }),
    stop: () => child.stdin.end(),
  };
}

const hex = (bytes) => Buffer.from(bytes).toString('hex');
const unhex = (text) => new Uint8Array(Buffer.from(text, 'hex'));
const utf8 = (text) => new TextEncoder().encode(text);
const text = (bytes) => new TextDecoder().decode(bytes);
const assert = (condition, message) => { if (!condition) throw new Error(message); };

let devices = 0;
const newName = () => `device-${++devices}`;

function openMlsDevice({ ask }) {
  const name = newName();
  return {
    name,
    library: 'openmls',
    keyPackage: () => ask(name, 'key-package'),
    create: (id, title) => ask(name, 'create', id, hex(utf8(title))),
    join: (welcome) => ask(name, 'join', welcome),
    epoch: () => ask(name, 'epoch'),
    send: (message) => ask(name, 'send', hex(utf8(message))),
    receive: async (message) => {
      const reply = await ask(name, 'receive', message);
      return reply.startsWith('text ') ? text(unhex(reply.slice(5))) : reply;
    },
    add: async (packages) => {
      const [commit, welcome] = (await ask(name, 'add', ...packages)).split(' ');
      return { commit, welcome };
    },
    update: async () => ({ commit: await ask(name, 'update') }),
    remove: async (member) => ({ commit: await ask(name, 'remove', member) }),
  };
}

async function clientDevice(client) {
  const name = newName();
  const trustAll = () => true;
  const { signKey, publicKey } = await (await client.ciphersuite()).signature.keygen();
  const signer = { signKey, signatureKey: publicKey, credential: utf8(name) };
  let state;
  let generated;
  const keep = async (next) => { state = await client.decodeState(client.encodeState(next)); };
  const commit = async (changes) => {
    const prepared = await client.commitChanges(state, changes, trustAll);
    await keep(prepared.state);
    return { commit: hex(prepared.commit), welcome: prepared.welcome && hex(prepared.welcome) };
  };
  return {
    name,
    library: 'ts-mls',
    title: () => client.groupName(state),
    keyPackage: async () => {
      [generated] = await client.createKeyPackages(signer, 1, false);
      return hex(generated.upload.data);
    },
    create: async (id, title) => keep(await client.foundGroup(unhex(id), signer, title, trustAll)),
    join: async (welcome) => keep(await client.joinFromWelcome(unhex(welcome),
      client.decodeKeyPackage(generated.upload.data), { ...generated.secret, signaturePrivateKey: signKey }, trustAll)),
    epoch: async () => `${client.groupEpoch(state)}:${hex(state.keySchedule.epochAuthenticator)}`,
    send: async (message) => {
      const sent = await client.encrypt(state, utf8(message), trustAll);
      await keep(sent.state);
      return hex(sent.body);
    },
    receive: async (message) => {
      const received = await client.receive(state, unhex(message), trustAll);
      await keep(received.state);
      return received.kind === 'application' ? text(received.plaintext) : 'commit';
    },
    add: (packages) => commit({ add: packages.map((data) => client.decodeKeyPackage(unhex(data))) }),
    update: () => commit({}),
    rename: (title) => commit({ name: title }),
    remove: (member) => commit({
      remove: [client.roster(state).find((leaf) => text(leaf.credential) === member).leafIndex],
    }),
  };
}

function generator(seed) {
  let state = seed;
  return (bound) => {
    state = (state * 1103515245 + 12345) % 2147483648;
    return Math.floor(state / 65536) % bound;
  };
}

async function scenario(founder, make, pick, steps, progress) {
  const other = founder === 'ts-mls' ? 'openmls' : 'ts-mls';
  let members = [await make(founder)];
  progress.at(`${founder} creates a group`);
  await members[0].create(hex(utf8(`founded by ${founder}`)), 'Team');

  const deliver = async (from, { commit, welcome }, what, joining = []) => {
    for (const member of members.filter((candidate) => candidate !== from)) {
      progress.at(`${member.library} receives: ${from.library} ${what}`);
      assert(await member.receive(commit) === 'commit', 'not a commit');
    }
    for (const member of joining) {
      progress.at(`${member.library} joins from the Welcome of ${from.library}`);
      await member.join(welcome);
      assert(!member.title || member.title(), 'the group name is missing');
    }
    members.push(...joining);
    progress.at(`after ${from.library} ${what}`);
    const epochs = await Promise.all(members.map((member) => member.epoch()));
    assert(new Set(epochs).size === 1, 'the members hold different epoch secrets');
    progress.done(`${from.library} ${what}`);
  };

  const talk = async () => {
    for (const from of members) {
      progress.at(`${from.library} sends a message`);
      const sent = `${from.name} says ${pick(1e6)}`;
      const body = await from.send(sent);
      for (const member of members.filter((candidate) => candidate !== from)) {
        progress.at(`${member.library} reads a message from ${from.library}`);
        assert(await member.receive(body) === sent, 'the text differs');
      }
      progress.done(`${from.library} sends`);
    }
  };

  const add = async (from, libraries) => {
    const joining = await Promise.all(libraries.map(make));
    progress.at(`${from.library} adds ${libraries.join(', ')}`);
    const added = await from.add(await Promise.all(joining.map((member) => member.keyPackage())));
    await deliver(from, added, 'adds', joining);
  };

  const remove = async (from, gone) => {
    progress.at(`${from.library} removes ${gone.library}`);
    const removal = await from.remove(gone.name);
    members = members.filter((member) => member !== gone);
    await deliver(from, removal, 'removes');
    const secret = await from.send('after the removal');
    for (const member of members.filter((candidate) => candidate !== from)) await member.receive(secret);
    assert(!await gone.receive(secret).then(() => true, () => false), 'a removed device still reads messages');
  };

  const rename = async (from, title) => {
    progress.at(`${from.library} renames`);
    await deliver(from, await from.rename(title), 'renames');
    assert(members.every((member) => !member.title || member.title() === title), 'the new name did not arrive');
  };

  await add(members[0], [other, founder, other]);
  await talk();
  for (let step = 0; step < steps; step++) {
    const from = members[pick(members.length)];
    const action = pick(6);
    if (action <= 1 && members.length < MAX_MEMBERS) {
      await add(from, [['ts-mls', 'openmls'][pick(2)]]);
    } else if (action === 2 && members.length > 4) {
      await remove(from, members.filter((member) => member !== from)[pick(members.length - 1)]);
    } else if (action === 3 && from.rename && founder === 'openmls') {
      await rename(from, `Name ${step}`);
    } else {
      progress.at(`${from.library} updates its keys`);
      await deliver(from, await from.update(), 'updates its keys');
    }
    await talk();
  }
}

const client = await loadClient();
buildPeer();
if (options['no-grease']) Math.random = () => 1;

const counts = {};
let where = '';
const progress = { at: (what) => { where = what; }, done: (what) => { counts[what] = (counts[what] ?? 0) + 1; } };
const peer = startPeer();
const make = (library) => library === 'ts-mls' ? clientDevice(client) : openMlsDevice(peer);
try {
  const pick = generator(Number(options.seed));
  for (const founder of ['ts-mls', 'openmls']) await scenario(founder, make, pick, Number(options.steps), progress);
  console.log(`PASS ${options.suite}, seed ${options.seed}`, counts);
} catch (error) {
  console.error(`FAIL ${options.suite}, seed ${options.seed}, while: ${where}`, error);
  process.exitCode = 1;
} finally {
  peer.stop();
}
