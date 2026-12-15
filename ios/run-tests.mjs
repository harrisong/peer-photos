// Run the production Swift signaling/RTC adapter against the same wire fixture
// as Chromium. The simulator trusts a test-only CA; app TLS policy is unchanged.
import { spawn, execFileSync } from 'node:child_process';
import { startManagedFixture } from '../web/tests/e2e/managed-helper.mjs';
import { startTrysteroFixture } from '../network/test-relay.mjs';

const id = process.env.SIMULATOR_ID;
if (!id) throw new Error('SIMULATOR_ID is required');
const fixture = await startManagedFixture({ useTurn: false });
const trystero = await startTrysteroFixture();
try {
  try { execFileSync('xcrun', ['simctl', 'boot', id], { stdio: 'ignore' }); } catch { /* Already booted. */ }
  execFileSync('xcrun', ['simctl', 'bootstatus', id, '-b'], { stdio: 'inherit' });
  execFileSync('xcrun', ['simctl', 'keychain', id, 'add-root-cert', fixture.certificate], { stdio: 'inherit' });
  // App-hosted XCTest reads the same fixture endpoint from its sandbox.
  execFileSync('xcrun', ['simctl', 'spawn', id, 'launchctl', 'setenv', 'PEERPHOTOS_SIGNAL_URL', fixture.url]);
  execFileSync('xcrun', ['simctl', 'spawn', id, 'launchctl', 'setenv', 'PEERPHOTOS_TRYSTERO_URL', trystero.url]);
  const child = spawn('xcodebuild', ['-project', 'ios/PeerPhotos.xcodeproj', '-scheme', 'PeerPhotos', '-destination', `platform=iOS Simulator,id=${id}`, 'CODE_SIGNING_ALLOWED=NO', 'test'], { stdio: 'inherit', env: { ...process.env, TEST_RUNNER_PEERPHOTOS_SIGNAL_URL: fixture.url, PEERPHOTOS_SIGNAL_URL: fixture.url, SIMCTL_CHILD_PEERPHOTOS_SIGNAL_URL: fixture.url, PEERPHOTOS_TRYSTERO_URL: trystero.url, TEST_RUNNER_PEERPHOTOS_TRYSTERO_URL: trystero.url, SIMCTL_CHILD_PEERPHOTOS_TRYSTERO_URL: trystero.url } });
  process.exitCode = await new Promise((resolve, reject) => { child.on('error', reject); child.on('exit', code => resolve(code ?? 1)); });
} finally {
  console.log('Trystero fixture message counts:', trystero.messages.reduce((counts, message) => { counts[message.type ?? message[0]] = (counts[message.type ?? message[0]] ?? 0) + 1; return counts; }, {}));
  await fixture.close(); await trystero.close();
}
