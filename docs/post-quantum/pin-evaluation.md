# Blinded PIN evaluation: replacement options

This is the evaluation for one of the tasks left in #816: the recovery protocol still blinds PINs
with P-256, and P-256 falls to Shor. It records the candidates, why each does or does not work, and
the recommended course. The protocol itself is in `PinEvaluator`/`PinService` (backend) and
`frontend/src/crypto/pin.ts` (client).

## The protocol today

1. The client hashes `userId:pin` onto P-256 (RFC 9380, `KanbanProject-PIN-V1-P256_...` DST) and
   blinds the point with a random scalar: `blindPin` → `b·P`.
2. `PinEvaluator.evaluate` answers with an ECDH under a secret scalar `s` derived from
   `MESSAGING_PIN_KEY`: `s·b·P`. The server only ever sees the blinded point.
3. The client unblinds (`b⁻¹·s·b·P = s·P`), derives a wrapping key and a proof through HKDF, and
   sends `SHA-256(proof)` as the verifier. `PinService.unlock` releases the wrapped identity key
   only for the right proof; every evaluation of a set PIN costs one of ten attempts.

The recovery key path is independent of the PIN (`identity_keys.wrapped_private` under a recovery
wrap), so a PIN change can never strand an account that has a recovery key.

## Why P-256 has to go

A Shor attacker who recorded one evaluation and its answer recovers the server scalar `s` from the
two points, then removes the blind from any recorded evaluation and brute-forces the six-digit PIN
offline. P-384 or P-521 would buy only a larger curve, not an answer. The blind factor itself is
ephemeral and never stored, but the discrete log problem is the whole construction.

## Candidates

| Candidate | Verdict |
|---|---|
| **RFC 9497 VOPRF on ristretto255/decaf448** | Standardized, audited, and the natural drop-in for the current ECDH — but still elliptic-curve. No gain against Shor. Rejected as a replacement. |
| **LWE- or CSIDH-based OPRFs from research** | Post-quantum, but no standard and no maintained library; implementing one from a paper is a research project with real risk. Not adoptable now. |
| **Hybrid: ML-KEM encapsulation mixed into the PIN secret** | Does not work. The server can compute the KEM shared secret (it holds the private key), so a Shor attacker who breaks the P-256 leg still learns everything the server knows. A useful hybrid needs the PQ part to be *blindly* evaluated, which is exactly an OPRF again. |
| **Client sends the PIN under ML-KEM to the server** | Loses blinding: the server (or whoever breaks the server) sees the PIN and can try it against the wrapped key offline. The whole point of the evaluator is that the server cannot. Rejected. |
| **Azure Key Vault / Managed HSM for the evaluator secret** | Key Vault offers sign/encrypt operations, not a custom blind evaluation, and no HSM supports this protocol. Rejected. |
| **Keep P-256 and compensate** | Does not remove the gap, but neither does any available alternative. See the recommendation. |

## Recommendation: keep the seam, wait for the standard

No production-grade post-quantum blinded evaluation exists in December 2026. Every available option
either keeps an elliptic curve or swaps an audited construction for a research one. So the current
protocol stays, and the eventual swap is made cheap and safe:

1. **The evaluator is versioned.** `PinEvaluator.VERSION` is `v1`, and v1 means exactly the bytes
   used before the version existed: the `KanbanProject-PIN-V1-P256_…` DST, the `KanbanProject PIN v1`
   HKDF salt and the `KanbanProject PIN key v1` scalar label. No PIN set before this change is
   invalidated. Every `identity_pins` row records the version it was set under
   (`evaluator_version`, V38). Clients send `PIN_EVALUATOR_VERSION` with every evaluation and every
   new PIN, and the server answers any other version with `PIN_VERSION_MISMATCH` (409: reload the
   page). A client from before the change sends no version and is treated as v1. A v2 evaluator
   brings its own DST and labels, so a recorded v1 evaluation means nothing to it.
2. **The re-set flow exists before it is needed.** A PIN stored under another version reports
   `set: false, resetRequired: true`. Unlocking with it answers `PIN_NOT_SET`, and evaluating it
   costs no attempt, because the evaluation is part of setting it again. An unlocked browser
   shows "set your PIN again" next to the Set PIN button. A browser that is not unlocked falls back
   to the recovery key or a device link, neither of which depends on the evaluator.
3. **Standardization is watched.** The daily `pq-oprf-watch.yml` searches the IETF datatracker for
   OPRF drafts and RFCs whose title or abstract names a post-quantum construction (lattice, LWE,
   isogeny, ML-KEM, …). It comments on #816 once per document and stage: individual draft,
   adopted by a group, RFC. It mirrors #829's ts-mls watcher.
4. **The setup screen says so.** Below the existing operator warning, setup now states that someone
   who records traffic today and later has a large quantum computer could work out the PIN, and
   that a recovery key is safe from that.

Moving to v2 is then: implement the new evaluator and client hashing under a new version, bump
`PinEvaluator.VERSION` and `PIN_EVALUATOR_VERSION` together, and ship. Each account sets its PIN
once more.

The residual anchor stays the same as today: the evaluator secret must remain secret. A
post-quantum OPRF removes the traffic-derived attack; it does not raise the six-digit entropy, so
the PIN is still offline-brute-forceable by whoever holds the server secret.
