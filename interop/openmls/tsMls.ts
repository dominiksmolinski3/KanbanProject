// Stands in for ts-mls while the frontend's crypto code is bundled, to swap the suite it asks for.
import { defaultCapabilities as realCapabilities, getCiphersuiteImpl as realSuite } from 'real-ts-mls';
import { DRAFT_SUITE, draftSuite } from './draftSuite';

export * from 'real-ts-mls';

const hybrid = process.env.INTEROP_SUITE === 'hybrid';

export const getCiphersuiteImpl: typeof realSuite = async (...args) => hybrid ? draftSuite() : realSuite(...args);

export const defaultCapabilities: typeof realCapabilities = (...args) => {
  const capabilities = realCapabilities(...args);
  return hybrid ? { ...capabilities, ciphersuites: [...capabilities.ciphersuites, DRAFT_SUITE as never] } : capabilities;
};
