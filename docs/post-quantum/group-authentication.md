# Post-quantum authentication inside groups

**Decision (31 December 2026): wait.** Messenger groups keep signing with Ed25519 until the ML-DSA
suites of [draft-ietf-mls-pq-ciphersuites](https://datatracker.ietf.org/doc/draft-ietf-mls-pq-ciphersuites/)
are an RFC and our MLS library supports them. "When to look again" lists what reopens this.

## The gap

The hybrid suite `0x0010` protects what a group says, not who is in it. Its ML-KEM key exchange keeps
recorded traffic secret from a later quantum computer. Its signatures are Ed25519, which such a
computer can forge: on key packages, on commits and on every message.

The hybrid device identity covers one step before that. An ML-DSA-65 signature proves that a device's
Ed25519 key belongs to the account. Nothing post-quantum covers what that key signs afterwards.

An attacker who can forge it could:

- **Join as somebody's device.** They sign a key package in the device's name with encryption keys
  of their own. The next person to add that device adds the attacker, who reads everything from then
  on. This also needs a way to place the key package: the victim's session, or control of our server.
- **Write as another member.** This needs the group's current secrets, so the attacker already is a
  member, or has broken into one of its devices.

## Why waiting is acceptable

- **Nothing recorded today is at risk.** A signature is checked when it arrives. Forging one years
  later does not open old messages, unlike key exchange, which is why that part was done first (#1010,
  #1011).
- **The attack needs a quantum computer while the group is in use**, together with a stolen session
  or our server.
- **The suites are not final.** On 31 December 2026 the draft was at the IESG with an open objection (a DISCUSS).
  Our library, ts-mls, has ML-DSA suites, but under its own numbers, and its X-Wing suites derive keys
  differently from the draft. We would build and test our own again, as we did for `0x0010`.
- **The cost is high for the group sizes we allow**, as shown below.

## What it would cost

Measured with ts-mls 2.1.0: one member creates a group and adds all the other devices in one commit.
These are its X-Wing suites with each signature algorithm. The draft's suites use the same signature
and nearly the same key sizes.

| | Ed25519 (today) | ML-DSA-44 | ML-DSA-65 |
|---|---|---|---|
| Key package | 2.7 KB | 8.5 KB | 10.9 KB |
| Message with 100 bytes of text | 334 B | 2,602 B | 3,491 B |
| Commit for 100 devices | 264 KB | 846 KB | 1,080 KB |
| Welcome for 100 devices | 257 KB | 615 KB | 765 KB |
| Commit for 200 devices | 530 KB | 1,698 KB | 2,168 KB |
| Devices that fit in one 1 MB commit | about 385 | about 120 | about 95 |

`MAX_HANDSHAKE_BYTES` is 1 MB and a conversation can have 100 people. With ML-DSA-44, a full
conversation stops fitting once its members average more than 1.2 devices.

## When to look again

`hybrid-mls-watch.yml` comments on #816 when the draft gets a revision or becomes an RFC, and when
ts-mls or OpenMLS releases something relevant. Take this up again when both are true:

1. The draft is an RFC, so the suite numbers and encodings are final.
2. ts-mls supports its ML-DSA suites, or we can supply one that passes `interop/openmls`.

Do not wait for these if a practical attack on elliptic curves becomes credible. The quickest answer
then is an ML-DSA signature from the account identity on every key package. That stops outsiders from
joining as somebody's device, and needs no new suite.

## What the work would be

- **Suite.** `0x0020` is the natural choice: the same hybrid key exchange as `0x0010`, with ML-DSA-44,
  the smallest of the three signatures.
- **Devices.** Each device needs an ML-DSA signing key, so it registers again and the account
  identity signs the new key.
- **Large groups.** Either raise the 1 MB limit, or add members over several commits.
- **Migration.** Reuse what moved groups from suite 1 to `0x0010`: a conversation moves when every
  live device has packages for the stronger suite.
