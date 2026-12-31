# Blinded PIN evaluation

The messaging PIN has six digits, so a million guesses find it. The PIN evaluator makes each guess
need an answer from the server, which counts them. It is built on P-256, which a large quantum
computer breaks, and no post-quantum replacement exists yet. Version 2 of the evaluator limits what
such an attacker gains.

The code is `PinEvaluator` and `PinService` (backend) and `frontend/src/crypto/pin.ts` (client).

## The protocol (v2)

1. The browser hashes `userId:pin` onto P-256 (RFC 9380, DST `KanbanProject-PIN-V2-P256_...`) to get
   a point `P`, picks a random `b` and makes a one-time ML-KEM-768 key pair. It sends `b·P` and the
   ML-KEM public key.
2. The server derives a scalar for this PIN,
   `s = HMAC-SHA512(MESSAGING_PIN_KEY, "KanbanProject PIN key v2 user " + userId + " salt " + salt)`
   reduced to `1..n-1`, and computes the x coordinate of `s·b·P`. A new PIN gets 32 random bytes of
   salt; a PIN that is set uses the salt stored with it.
3. The server encapsulates to the ML-KEM key and encrypts the answer with AES-256-GCM under the
   shared secret. A random nonce comes before the ciphertext. The additional data is
   `KanbanProject PIN answer v2` followed by `b·P`.
4. The browser decrypts the answer, removes `b`, and derives a wrapping key and a proof from the x
   coordinate of `s·P` with HKDF (salt `KanbanProject PIN v2`).
5. When a PIN is set, the server stores the identity key sealed under the wrapping key,
   `SHA-256(proof)` and the salt. To unlock, the browser sends the proof and gets the sealed key back.

Checking a PIN that is set costs one of ten attempts. A correct unlock or a new PIN gives them back.
The recovery key does not depend on the PIN.

An answer for a new PIN is free, because it only fits the salt made for it. The server always picks
that salt itself. Without the salt, someone with a stolen session could collect the proof of every
PIN before the account sets one, and then unlock at the first try. If the browser picked the salt,
they could send one from an old copy of the database and try PINs against that copy for free.

## What v2 changes against a quantum attacker

Shor's algorithm finds `s` from one pair of `b·P` and `s·b·P`. With `s`, and with the verifier or the
sealed key, an attacker can try every PIN on their own machine.

| Attacker | v1 | v2 |
|---|---|---|
| Has an account of their own, and a leaked database | One evaluation of their own PIN gives the scalar of every account | It gives the scalar of their own PIN only |
| Recorded the traffic of an unlock, and later breaks TLS | The recording holds the pair, the proof and the sealed key | The answer is encrypted with ML-KEM, so the recording does not hold the pair |
| Is signed in as the victim, and has a leaked database or a recorded unlock | Succeeds | Succeeds, after one counted evaluation |
| Holds `MESSAGING_PIN_KEY` and a copy of the database | Succeeds, without a quantum computer | The same |

The last two rows need a real post-quantum OPRF, or hardware that counts the attempts. Neither row is
new, and a recovery key without a PIN avoids both.

The ML-KEM key pair is not authenticated by itself. It protects recordings, not a connection that
someone is actively changing; that is the job of TLS.

## Moving from v1

The server supports both versions, and every `identity_pins` row records its own
(`evaluator_version`, V38).

- A v1 PIN is still evaluated and unlocked with v1. v1 is refused for everything else: accounts
  without a PIN, v2 PINs and new PINs. The answer is `PIN_VERSION_MISMATCH` (409, reload the page).
- After a v1 unlock the browser knows the PIN, so it saves the PIN again with v2 without asking.
  If that fails, the unlock still counts and the next one tries again.
- A browser that is already unlocked does not know the PIN. The status has `resetRequired: true`,
  and the browser asks the user to choose the PIN again.
- A v1 PIN cannot be checked with v2, and the v2 answers for its replacement come with a new salt. So
  nobody can collect v2 proofs before the account moves.
- Clients from v3.0.0 or earlier know only v1. They cannot set a PIN any more, and cannot unlock one
  that has moved to v2.

Setting the PIN again does not protect old recordings. A recorded v1 unlock holds the identity key
sealed under the v1 PIN, and that key stays the same. It also opens the history backup. Only "Start
over", which makes a new identity, helps an account whose traffic was recorded.

The v1 code can go once no `identity_pins` row has `evaluator_version = 'v1'`.

## What was considered

| Candidate | Verdict |
|---|---|
| RFC 9497 OPRFs on ristretto255 or decaf448 | Standardized, but still elliptic curves. No gain against Shor. |
| OPRFs from lattices or isogenies | No standard and no maintained library. |
| The PIN sent to the server under ML-KEM | The server would see the PIN. The evaluator exists so that it does not. |
| Managed HSM for the scalar | Key Vault and Managed HSM have no operation for this protocol. |
| Sealing the stored verifier and key with a server key | Adds little: the key would sit next to `MESSAGING_PIN_KEY`, so whoever gets one gets both. |
| A scalar per PIN and an encrypted answer | Chosen. Standard parts, and it removes the two attacks that do not involve the victim's session or the server. |

## When a post-quantum OPRF exists

`pq-oprf-watch.yml` searches the IETF datatracker daily and comments on #816 when a draft or RFC
appears. A new evaluator is a new `PinEvaluator.VERSION` with its own labels, and accounts move to it
the way they moved to v2.
