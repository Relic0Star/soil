// Run manually only after the test JVM has stopped.
import {restoreTestPolicy} from '../test/integration/test-policy.mjs';
if(process.argv.length!==3)throw Error('node tools/RestoreTestPolicy.mjs <stopped test folder>');
restoreTestPolicy(process.argv[2]);
console.log('Restored original test configuration');
