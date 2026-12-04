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

No production-grade post-quantum blinded evaluation exists in December 2026; every available option
either keeps an elliptic curve or replaces research with guesswork. The right move is to keep the
current protocol and make the eventual swap cheap and safe:

1. **Version the evaluator.** Extend `MessagingProperties`/`PinEvaluator` with an algorithm label
   (e.g. `pin-evaluator-version: v1`) and mix it into the blinding DST and the key derivation
   label, so a future `v2` evaluator can run side by side and a recorded evaluation cannot be
   replayed against another algorithm. Replacing the evaluator invalidates every PIN either way —
   the version is what makes that a *detectable, coordinated* invalidation.
2. **Define the re-set flow now.** When the evaluator algorithm changes, every account must set the
   PIN again before messaging unlocks (`PinStatusDto` already models configured vs. set); the
   recovery key is unaffected, so recovery keeps working throughout.
3. **Watch for the standard.** The `hybrid-mls-watch.yml` watcher covers ts-mls only. Add an
   equivalent daily watcher for a standardized post-quantum OPRF/VOPRF (NIST/IRTF work) that
   comments on #816 when one is published, mirroring #829.
4. **Say so in the setup screen.** The messaging setup already states that the server operator can
   brute-force the PIN; add that a quantum attacker who recorded pre-hybrid TLS can too, once
   Shor-scale machines exist.

The residual anchor stays the same as today: the evaluator secret must remain secret. A
post-quantum OPRF removes the traffic-derived attack; it does not raise the six-digit entropy, so
the PIN is still offline-brute-forceable by whoever holds the server secret.
