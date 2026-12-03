import assert from 'node:assert/strict';
import {
  chmodSync,
  existsSync,
  mkdtempSync,
  mkdirSync,
  readFileSync,
  rmSync,
  statSync,
  writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { releaseTargets, releaseVersion } from '../../../compiler/scripts/release-model.mjs';
import {
  sharedRuntimeJars,
  stageCliBundle,
  targetLauncher,
  targetRuntimeJava,
  verifyCliVersion,
} from './release-package.mjs';
import { packageIgnore } from './vsce-package.mjs';

assert.equal(releaseVersion('0.1.0'), '0.1.0');
assert.throws(() => releaseVersion('v0.1.0'));
assert.throws(() => releaseVersion('0.1'));
assert.equal(targetLauncher('win32-x64'), join('norm', 'bin', 'norm.bat'));
assert.equal(targetLauncher('linux-x64'), join('norm', 'bin', 'norm'));
assert.equal(targetLauncher('darwin-arm64'), join('norm', 'bin', 'norm'));
assert.throws(() => targetLauncher('darwin-x64'));
assert.equal(targetRuntimeJava('win32-x64'), join('norm', 'runtime', 'bin', 'java.exe'));
assert.equal(targetRuntimeJava('linux-x64'), join('norm', 'runtime', 'bin', 'java'));
assert.throws(() => targetRuntimeJava('darwin-x64'));
assert.equal(packageIgnore('out/test/**\n', 'server'), 'out/test/**\n\nserver/**\n');

const extensionRoot = resolve(import.meta.dirname, '..');
const extensionPackage = JSON.parse(readFileSync(join(extensionRoot, 'package.json'), 'utf8'));
assert.equal(extensionPackage.license, 'MPL-2.0');
assert.equal(extensionPackage.icon, 'images/norm-256.png');
assert.deepEqual(extensionPackage.contributes.languages[0].icon, {
  light: './images/norm-file.png',
  dark: './images/norm-file.png',
});
for (const asset of ['norm-256.png', 'norm-file.png']) {
  assert.deepEqual(
    [...readFileSync(join(extensionRoot, 'images', asset)).subarray(0, 8)],
    [137, 80, 78, 71, 13, 10, 26, 10],
  );
}

const root = mkdtempSync(join(tmpdir(), 'norm-release-'));
try {
  const binary = join(root, process.platform === 'win32' ? 'norm.cmd' : 'norm');
  writeFileSync(
    binary,
    process.platform === 'win32' ? '@echo off\r\necho norm 0.1.0\r\n' : '#!/bin/sh\necho norm 0.1.0\n',
  );
  chmodSync(binary, 0o755);
  verifyCliVersion(binary, '0.1.0');
  assert.throws(() => verifyCliVersion(binary, '0.1.1'));

  const binaries = join(root, 'binaries');
  for (const { target } of releaseTargets) {
    const targetRoot = join(binaries, `runtime-${target}`);
    const directory = join(targetRoot, 'norm');
    mkdirSync(join(directory, 'bin'), { recursive: true });
    mkdirSync(join(directory, 'lib'), { recursive: true });
    mkdirSync(join(directory, 'runtime', 'bin'), { recursive: true });
    const launcher = join(targetRoot, targetLauncher(target));
    writeFileSync(launcher, target);
    writeFileSync(join(directory, 'lib', 'compiler.jar'), target);
    const runtimeJava = join(targetRoot, targetRuntimeJava(target));
    writeFileSync(runtimeJava, target);
    if (process.platform !== 'win32') chmodSync(runtimeJava, 0o644);
  }
  const extension = join(root, 'extension');
  mkdirSync(extension);
  const staged = stageCliBundle(binaries, extension);
  assert.deepEqual(
    staged,
    releaseTargets.map(({ target }) => join(extension, 'bin', target, 'norm')),
  );
  for (const { target } of releaseTargets) {
    assert.equal(
      readFileSync(join(extension, 'bin', target, targetLauncher(target)), 'utf8'),
      target,
    );
    assert.ok(existsSync(join(extension, 'bin', target, 'norm', 'lib', 'compiler.jar')));
    assert.ok(existsSync(join(extension, 'bin', target, targetRuntimeJava(target))));
    if (process.platform !== 'win32' && target !== 'win32-x64') {
      assert.notEqual(
        statSync(join(extension, 'bin', target, targetRuntimeJava(target))).mode & 0o111,
        0,
      );
    }
  }
  assert.deepEqual(stageCliBundle(binaries, extension, 'linux-x64'), [join(extension, 'bin', 'linux-x64', 'norm')]);
  assert.equal(existsSync(join(extension, 'bin', 'win32-x64')), false);
  assert.throws(() => stageCliBundle(binaries, extension, 'unknown'), /Unsupported release target/);
  const sources = releaseTargets.map(({ target }) => join(binaries, `runtime-${target}`, 'norm'));
  for (const source of sources) {
    writeFileSync(join(source, 'lib', 'common.jar'), 'common');
    writeFileSync(join(source, 'lib', 'README.txt'), 'same');
  }
  writeFileSync(join(sources[0], 'lib', 'platform-only.jar'), 'different');
  assert.deepEqual(sharedRuntimeJars(sources), ['common.jar']);
  assert.deepEqual(sharedRuntimeJars(sources.slice(0, 1)), []);
  const singlePlatform = stageCliBundle(binaries, extension, 'linux-x64')[0];
  assert.ok(existsSync(join(singlePlatform, 'lib', 'common.jar')));
  assert.equal(existsSync(join(extension, 'bin', 'shared')), false);
  assert.ok(existsSync(join(extension, 'bin', 'linux-x64', targetRuntimeJava('linux-x64'))));
  if (process.platform !== 'win32') {
    assert.notEqual(statSync(join(extension, 'bin', 'linux-x64', targetRuntimeJava('linux-x64'))).mode & 0o111, 0);
  }
} finally {
  rmSync(root, { recursive: true, force: true });
}

console.log('Norm release packaging tests succeeded.');
