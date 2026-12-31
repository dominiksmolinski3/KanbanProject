export const ONE_TIME_PACKAGES = 100;

export const REFILL_BELOW = 20;

export type PinVersion = 'v1' | 'v2';

/** New PINs use v2. v1 only unlocks a PIN that was set with it. */
export const PIN_EVALUATOR_VERSION: PinVersion = 'v2';

// MLS cipher suite ids, matching MlsSuite on the server.
export const CLASSIC_SUITE = 0x0001;
export const HYBRID_SUITE = 0x0010;

/** Weakest first: a conversation only ever moves to a later one. */
export const SUITES: readonly number[] = [CLASSIC_SUITE, HYBRID_SUITE];

export const isStronger = (suite: number, than: number) => SUITES.indexOf(suite) > SUITES.indexOf(than);
