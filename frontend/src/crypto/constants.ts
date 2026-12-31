export const ONE_TIME_PACKAGES = 100;

export const REFILL_BELOW = 20;

// MLS cipher suite ids, matching MlsSuite on the server.
export const CLASSIC_SUITE = 0x0001;
export const HYBRID_SUITE = 0x0010;

/** Weakest first: a conversation only ever moves to a later one. */
export const SUITES: readonly number[] = [CLASSIC_SUITE, HYBRID_SUITE];

export const isStronger = (suite: number, than: number) => SUITES.indexOf(suite) > SUITES.indexOf(than);
