# Device identity signature migration (Ed25519 → ML-DSA)

This is the plan for one of the tasks left in #816: replace the Ed25519 identity key that
authenticates messenger devices. Ed25519 signatures are forgeable by a quantum attacker (Shor), so
every signature this key produces must eventually be produced by a post-quantum scheme instead.
Nothing here changes until the design is agreed; the rollout steps are numbered so they can become
issues.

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

## Follow-up work

- Audit `@noble/post-quantum` (or whichever library is chosen) the way `@noble/curves` 2.0.1 is
  pinned and audited for ts-mls.
- Keep the signing in the web worker (`crypto/worker.ts` is the only place that holds private keys).
- The MLS suite's own Ed25519 (device `signKey`s and credentials) migrates with the messenger
  group suite task in #816, not here; the identity signature is a separate layer on top.
