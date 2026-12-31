# OpenMLS interoperability check

Runs the messenger's own group code (`frontend/src/crypto`, on the installed ts-mls) against
[OpenMLS](https://github.com/openmls/openmls) in the same groups. Both libraries take turns founding
a group, adding and removing devices, updating keys and sending messages. After every commit all
members must hold the same epoch secret, and a removed device must not read the next message.

Needs Docker and an installed frontend (`npm ci --force` in `frontend/`). The first run compiles
OpenMLS, which takes a few minutes. CI does not run this check.

```bash
node interop/openmls/run.mjs                    # draft suite 0x0010, X25519 + ML-KEM-768
node interop/openmls/run.mjs --suite classic    # the suite the app uses today
node interop/openmls/run.mjs --seed 7 --steps 20
```

- `--no-grease` turns off the random GREASE values ts-mls advertises. ts-mls 2.0.1 puts GREASE
  extensions in most key packages without listing them as supported, and OpenMLS refuses those with
  `UnsupportedExtension`. ts-mls 2.1.0 lists them.
- Groups are renamed only when OpenMLS founded them. OpenMLS accepts a new name only in a group
  whose `required_capabilities` list the name extension, and the app does not set that yet.
- `draftSuite.ts` is the draft's suite for ts-mls. The X-Wing suites built into ts-mls derive keys
  differently and do not interoperate.

The compiled peer and the crate cache live in the Docker volumes `kanban-openmls-interop-target` and
`kanban-openmls-interop-cargo`.
