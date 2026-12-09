/* global process */
import { readFileSync } from 'fs';
import { join } from 'path';

export const keyLogVectors = JSON.parse(readFileSync(
  join(process.cwd(), '..', 'backend', 'src', 'test', 'resources', 'key-log-vectors.json'), 'utf8'));
