import { chmodSync, copyFileSync, cpSync, mkdirSync, readFileSync, readdirSync, rmSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { packageVsix } from './vsce-package.mjs';
import { releaseTargets, releaseVersion } from '../../../compiler/scripts/release-model.mjs';
const launcherGenerator = resolve(
  import.meta.dirname,
  '../../../../gradle/build-logic/src/main/java/dev/w0fv1/norm/packaging/RuntimeLauncherGenerator.java',
);
const targetLaunchers = new Map(releaseTargets.map(({ target, launcher }) => [target, launcher]));

export function targetLauncher(target) {
  const launcher = targetLaunchers.get(target);
  if (!launcher) throw new Error(`Unsupported release target: ${target}`);
  return join('norm', launcher);
}

export function targetRuntimeJava(target) {
  if (!targetLaunchers.has(target)) throw new Error(`Unsupported release target: ${target}`);
  return join(
    'norm',
    'runtime',
    'bin',
    target === 'win32-x64' ? 'java.exe' : 'java',
  );
}

export function verifyCliVersion(binary, version) {
  const expected = `norm ${releaseVersion(version)}`;
  const commandScript = process.platform === 'win32' && /\.(?:bat|cmd)$/i.test(binary);
  const result = spawnSync(
    commandScript ? (process.env.ComSpec ?? 'cmd.exe') : binary,
    commandScript ? ['/d', '/c', 'call', binary, '--version'] : ['--version'],
    { encoding: 'utf8' },
  );
  if (result.error) throw result.error;
  if (result.status !== 0) {
    throw new Error(`Norm CLI version check failed with exit code ${result.status}`);
  }
  const actual = result.stdout.trim();
  if (actual !== expected) {
    throw new Error(`Norm CLI version mismatch: expected "${expected}", received "${actual}"`);
  }
}

export function sharedRuntimeJars(sources) {
  if (sources.length < 2) return [];
  const libraries = sources.map((source) => {
    const directory = join(source, 'lib');
    return new Set(
      readdirSync(directory, { withFileTypes: true })
        .filter((entry) => entry.isFile() && entry.name.endsWith('.jar'))
        .map((entry) => entry.name),
    );
  });
  return [...libraries[0]].sort().filter((name) => {
    if (!libraries.every((set) => set.has(name))) return false;
    const hash = (source) => createHash('sha256').update(readFileSync(join(source, 'lib', name))).digest('hex');
    const expected = hash(sources[0]);
    return sources.slice(1).every((source) => hash(source) === expected);
  });
}

export function generateSharedLauncher(java, gson, descriptor, destination, sharedModulePath) {
  const result = spawnSync(java, [
    '--class-path', gson,
    launcherGenerator, 'from-descriptor',
    descriptor, destination, 'lib', sharedModulePath.replaceAll('\\', '/'),
  ], { encoding: 'utf8' });
  if (result.error) throw result.error;
  if (result.status !== 0) throw new Error(`Cannot generate VSIX launcher: ${result.stderr}`);
}

export function stageCliBundle(binaries, extensionRoot, target) {
  const targets = target === undefined ? releaseTargets : releaseTargets.filter(value => value.target === target);
  if (targets.length === 0) throw new Error(`Unsupported release target: ${target}`);
  const bin = join(extensionRoot, 'bin');
  const sources = targets.map(({ target }) => join(resolve(binaries), `runtime-${target}`, 'norm'));
  const shared = sharedRuntimeJars(sources);
  const excluded = new Set(shared.map((name) => join('lib', name)));
  rmSync(bin, { recursive: true, force: true });
  const destinations = targets.map(({ target, launcher }, index) => {
    const source = sources[index];
    const destination = join(bin, target, 'norm');
    mkdirSync(dirname(destination), { recursive: true });
    cpSync(source, destination, {
      recursive: true,
      errorOnExist: true,
      filter: (path) => !excluded.has(relative(source, path)),
    });
    chmodSync(join(destination, launcher), 0o755);
    if (target !== 'win32-x64') {
      chmodSync(join(bin, target, targetRuntimeJava(target)), 0o755);
    }
    return destination;
  });

  if (shared.length > 0) {
    const sharedLib = join(bin, 'shared', 'lib');
    mkdirSync(sharedLib, { recursive: true });
    for (const name of shared) copyFileSync(join(sources[0], 'lib', name), join(sharedLib, name));

    const host = `${process.platform}-${process.arch}`;
    const hostIndex = targets.findIndex(({ target }) => target === host);
    const java = join(bin, host, targetRuntimeJava(host));
    const gson = join(sources[hostIndex], 'lib', 'com.google.gson.jar');
    for (const [index, destination] of destinations.entries()) {
      generateSharedLauncher(
        java, gson, join(sources[index], 'bin', 'launcher.json'),
        join(destination, 'bin'), relative(destination, sharedLib),
      );
    }
  }
  return destinations;
}

function packageExtension(version, binaries, output) {
  const extensionRoot = resolve(dirname(fileURLToPath(import.meta.url)), '..');
  stageCliBundle(binaries, extensionRoot);
  const destination = resolve(output);
  mkdirSync(dirname(destination), { recursive: true });
  packageVsix({
    extensionRoot,
    destination,
    excludedDirectory: 'server',
    version: releaseVersion(version),
  });
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  if (process.argv.length !== 5) {
    throw new Error('Usage: release-package.mjs <version> <binaries> <output>');
  }
  packageExtension(...process.argv.slice(2));
}
