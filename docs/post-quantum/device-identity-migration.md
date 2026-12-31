# Device identity signature migration (Ed25519 → ML-DSA)

This is the plan for one of the tasks left in #816: replace the Ed25519 identity key that
authenticates messenger devices. Ed25519 signatures are forgeable by a quantum attacker (Shor), so
every signature this key produces must eventually be produced by a post-quantum scheme instead.
Steps 1-4 below are implemented. Step 5, the cutoff, waits until every supported client verifies
ML-DSA. "As built" at the end records where the implementation goes beyond this plan or differs
from it.

## What the identity key signs

The identity key pair is generated in the browser (`createIdentity`, `frontend/src/crypto/keys.ts`)
as Ed25519. The 32-byte raw public key is stored in `identity_keys.public_key`; the PKCS#8 private
key never reaches the server — it travels only sealed under a device link, the PIN wrap or the
recovery wrap. The server verifies three labeled signatures in `IdentitySignatures`:

| Label | Artifact | Server verification |
|---|---|---|
| `KanbanProject messaging device v1` | `signatureKey ‖ credential` per device | `CryptoKeyService.registerDevice` |
| `KanbanProject messaging PIN v1` | wrapped private key `‖` verifier | `PinService.setPin` |
| `KanbanProject messaging recovery v1` | wrapped private key | `CryptoKeyService.setRecoveryKey` |

Other clients verify the per-device signature against the member's identity key before trusting an
MLS credential (`signatureHolds` / `trust()` in `frontend/src/crypto/engine.ts`). Identity changes
are published through the `key_log` hash chain and shown as the 60-digit security code; replacing
the key today means `PUT /crypto/identity`, which revokes every device, drops key packages and
deletes the PIN.

## Why Ed25519 has to go

A Shor-capable attacker can forge identity signatures and sign anything the identity signs:
register directory entries that pass `signatureHolds`, or replace a PIN wrap (`PUT /pin`) and a
recovery wrap (`PUT /identity/backup`) with bytes wrapping their own key. Registration and wraps
additionally require a valid session, and the sessions are HMAC (unaffected beyond Grover), so the
signature is not the only layer — but it is the layer that binds devices, PINs and recovery to the
account's messaging identity, and it must not remain forgeable.

## Candidate algorithms

- **ML-DSA-65 (FIPS 204).** The replacement. The shipped JDK 25 exposes ML-DSA since JDK 24
  (JEP 497): `KeyPairGenerator`/`KeyFactory`/`Signature` with `NamedParameterSpec` names such as
  `ML-DSA-65`. Public key 1,952 bytes, signature 3,309 bytes — larger than Ed25519's 32/64, but
  `identity_keys.public_key` and `crypto_devices.identity_signature` are `bytea` and the payloads
  stay far below the API limits. Browsers do not implement ML-DSA in WebCrypto (as of December
  2026), so the client side needs a JavaScript implementation; `@noble/post-quantum` fits a stack
  that already depends on `@noble/curves` and `@noble/hashes`.
- **SLH-DSA (FIPS 205).** The conservative option, and slower with much larger signatures. Keep as
  a fallback decision, not the default.
- **Dual signatures during rollout.** New identities carry an Ed25519 key and an ML-DSA-65 key and
  sign each artifact with both; clients verify whichever they can. This is what makes a staged
  rollout possible at all.

## Rollout design

1. **Version the signature wire format.** New labels bind the algorithm so a signature can never be
   replayed across schemes: `KanbanProject messaging device v2 ML-DSA-65`, and likewise for PIN and
   recovery. `IdentitySignatures` dispatches on the label/version instead of assuming Ed25519.
2. **Extend the stored identity.** Add `key_type` (`ed25519`, `ml-dsa-65`, later `hybrid`) to
   `identity_keys` and a nullable `public_key_ml_dsa`. The directory (`DirectoryEntryDto`) and the
   key log (`KeyChange`) publish both keys. Old clients ignore the new field and keep verifying
   Ed25519; new clients verify ML-DSA when the entry carries it.
3. **Hybrid identities for new keys.** `createIdentity` generates both pairs; `PUT /crypto/identity`
   accepts the ML-DSA key and its signatures for the PIN and recovery wraps.
4. **In-place upgrade for existing identities.** A new endpoint (or an extension of
   `PUT /crypto/identity`) adds an ML-DSA key to an existing identity **without** revoking devices
   or deleting PINs — the request is authenticated by the session and signed by the current Ed25519
   key. The destructive replace stays available for Start over. After the upgrade, new device
   registrations and PIN/recovery wraps must carry the ML-DSA signature, so a downgrade attack
   cannot keep an upgraded identity on Ed25519 only.
5. **Cutoff.** Once every supported client verifies ML-DSA, reject Ed25519-only signatures for
   identities that have an ML-DSA key, mark Ed25519-only identities as needing an upgrade in
   `CryptoStatusDto`, and drop the Ed25519 key from the directory. Recorded traffic from before the
   cutoff was signed with Ed25519 and can be forged later; that is inherent to any signature
   migration and is why the rollout window should be short.

## Trust on replacement

`key_log` and the security code already let peers notice that an identity changed. The upgrade path
in step 4 is visible there as an identity change, and the directory carrying both keys is what lets
mixed-version clients verify each other during coexistence. Device links carry the private key and
are already quantum-safe for confidentiality since #826 (the 256-bit PSK in the link code, not the
P-256 KEM, protects the sealed identity), so a linked device receives the ML-DSA private key over a
protected channel.

## As built (steps 1-4)

- **The ML-DSA key is derived, not stored.** `mlDsaIdentity` (`keys.ts`) runs HKDF-SHA-256 over the
  32-byte Ed25519 *seed* in the PKCS#8 (info `KanbanProject identity ML-DSA-65 seed v1`) and feeds the
  result to ML-DSA-65 key generation. Shor recovers the Ed25519 *scalar* from the public key, but the
  scalar is SHA-512 of the seed, so the seed and the ML-DSA key stay out of reach. As a result, every
  existing wrap of the Ed25519 key (PIN, recovery key, device link, the browser's own sealed copy) also
  carries the ML-DSA key, with no new format. A device restored from a recovery key made before the
  upgrade can still sign with ML-DSA.
- **Binding.** A hybrid identity stores two binding signatures over `Ed25519 key ‖ ML-DSA key`, one by
  each key under its own label (`… identity binding v2 Ed25519` / `… v2 ML-DSA-65`). The server checks
  both before it accepts the ML-DSA key, and so does every client before it trusts a directory entry.
- **Server rule (step 4's downgrade protection).** `IdentitySignatures.verify(IdentityKey, Artifact, …)`
  requires the Ed25519 signature always, and the ML-DSA one too whenever the identity is hybrid. That
  covers device registration, PIN wraps and recovery wraps. The v1 Ed25519 labels are unchanged, so
  the Ed25519 half of a hybrid signature is the same bytes an old client makes.
- **Storage (V39).** `identity_keys.key_type` (`ed25519` | `hybrid`), `public_key_ml_dsa` and both
  binding signatures, with a check constraint that keeps them all-or-nothing.
  `crypto_devices.identity_signature_ml_dsa` holds the device's ML-DSA signature. The directory
  serves all of them, and `GET /crypto/status` adds `keyType`, `publicKeyMlDsa` and each device's
  `credential`.
- **New identities are hybrid** (`createIdentity` binds both keys). **Existing ones upgrade
  themselves:** once a browser holds the identity and the status says `ed25519`, it calls
  `PUT /crypto/identity/ml-dsa` with the binding and an ML-DSA signature for *every* live device.
  The server refuses the upgrade unless all live devices are covered, so no device is revoked, no
  PIN is deleted and no key package is dropped. An identity that is already hybrid cannot swap its
  ML-DSA key this way (409); starting over is the only way to replace it.
- **Clients.** `trust()` checks the binding of a hybrid member and then needs a valid ML-DSA
  signature from each of that member's *live* devices. A revoked device from before the upgrade may
  lack one, because it only matters for attributing history. The upgrade writes a key log `IDENTITY`
  entry whose subject is `Ed25519 key ‖ ML-DSA key`, so contacts see "identity changed". The safety
  number of a hybrid party hashes `Ed25519 key ‖ SHA-512(ML-DSA key)`, so the code people compare
  covers the post-quantum key too.
- **Downgrade protection on clients.** A browser records the ML-DSA key it first saw bound to an
  Ed25519 identity key. From then on it trusts no device of that identity if the directory leaves the
  ML-DSA key out or serves another one, and it reports the contact as "identity changed". An identity
  the browser has only ever seen as Ed25519-only is still accepted, until step 5.
- **Libraries.** `@noble/post-quantum` (pinned exactly in `frontend/package.json`) signs in the browser, and the JDK's
  `ML-DSA-65` verifies on the server. `IdentitySignaturesTest` verifies a signature noble made, so a
  disagreement between the two shows up in CI rather than at registration. ts-mls names the same
  exact version as a peer dependency, so the two are upgraded together.
- **Old clients** that predate this change keep working against Ed25519-only identities. For a
  hybrid identity they cannot register a device or set a PIN (no ML-DSA signature), and they need a
  refresh, as with #826.

## Follow-up work

- Audit `@noble/post-quantum` the way `@noble/curves` is pinned and audited for ts-mls.
- Step 5, the cutoff: reject Ed25519-only identities, mark them in `CryptoStatusDto` and drop the
  Ed25519 requirement from the trust rule once every client in use verifies ML-DSA.
- Keep the signing in the web worker (`crypto/worker.ts` is the only place that holds private keys).
- The MLS suite's own Ed25519 (device `signKey`s and credentials) is a separate layer. The hybrid
  suite the messenger uses still signs with it; [group-authentication.md](group-authentication.md) says why.
