// This entry point only accepts the exact utility-strict installation.
import {runStrictCrowd} from './server-crowd.mjs';
await runStrictCrowd(process.argv.slice(2));
