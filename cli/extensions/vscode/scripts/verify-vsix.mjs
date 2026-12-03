import { extractPrefix } from './extract-vsix.mjs';
import { createHash } from 'node:crypto';
import {
  chmodSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  rmSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import { join, relative, resolve } from 'node:path';
import yauzl from 'yauzl';
import { releaseTargets, releaseVersion } from '../../../compiler/scripts/release-model.mjs';
import {
  generateSharedLauncher,
  sharedRuntimeJars,
  targetLauncher,
  targetRuntimeJava,
  verifyCliVersion,
} from './release-package.mjs';

if (process.argv.length !== 5) {
  throw new Error('Usage: verify-vsix.mjs <version> <binaries> <vsix>');
}

const version = releaseVersion(process.argv[2]);
const binaries = resolve(process.argv[3]);
const vsix = resolve(process.argv[4]);
const targets = releaseTargets.map(({ target }) => target);
const launcherEntries = targets.map(
  (target) => `extension/bin/${target}/${targetLauncher(target).replaceAll('\\', '/')}`,
);
const runtimeEntries = targets.map(
  (target) => `extension/bin/${target}/${targetRuntimeJava(target).replaceAll('\\', '/')}`,
);
const directory = mkdtempSync(join(tmpdir(), 'norm-vsix-'));
try {
  const hostTarget = `${process.platform}-${process.arch}`;
  const sources = targets.map((target) => join(binaries, `runtime-${target}`, 'norm'));
  const shared = new Set(sharedRuntimeJars(sources));
  const hostArtifact = join(binaries, `runtime-${hostTarget}`);
  const java = join(hostArtifact, targetRuntimeJava(hostTarget));
  const gson = join(hostArtifact, 'norm', 'lib', 'com.google.gson.jar');
  if (shared.size) chmodSync(java, 0o755);
  const shipped = new Map();
  const add = (entry, source) => {
    if (!shipped.has(entry)) shipped.set(entry, []);
    shipped.get(entry).push(source);
  };
  for (const [index, target] of targets.entries()) {
    const source = sources[index];
    const root = `extension/bin/${target}/norm`;
    let launcher = join(binaries, `runtime-${target}`, targetLauncher(target));
    if (shared.size) {
      const reference = join(directory, 'reference', 'bin');
      const expectedRuntime = join(reference, target, 'norm');
      const expectedBin = join(expectedRuntime, 'bin');
      generateSharedLauncher(
        java, gson, join(source, 'bin', 'launcher.json'), expectedBin,
        relative(expectedRuntime, join(reference, 'shared', 'lib')),
      );
      launcher = join(reference, target, targetLauncher(target));
    }
    add(launcherEntries[index], launcher);
    add(runtimeEntries[index], join(binaries, `runtime-${target}`, targetRuntimeJava(target)));
    for (const license of ['LICENSE', 'LICENSING.md']) add(`${root}/${license}`, join(source, license));
    for (const name of readdirSync(join(source, 'lib')).filter((name) => name.endsWith('.jar'))) {
      const entry = shared.has(name) ? `extension/bin/shared/lib/${name}` : `${root}/lib/${name}`;
      add(entry, join(source, 'lib', name));
    }
  }

  const entries = await readEntries(vsix, [
    'extension/package.json',
    'extension.vsixmanifest',
    'extension/images/norm-256.png',
    'extension/images/norm-file.png',
    ...shipped.keys(),
  ], ['extension/server/']);
  const extensionPackage = JSON.parse(entries.get('extension/package.json').content.toString('utf8'));
  if (extensionPackage.version !== version) {
    throw new Error(
      `VSIX package version mismatch: expected ${version}, received ${extensionPackage.version}`,
    );
  }
  if (
    extensionPackage.icon !== 'images/norm-256.png' ||
    extensionPackage.contributes.languages[0].icon.light !== './images/norm-file.png' ||
    extensionPackage.contributes.languages[0].icon.dark !== './images/norm-file.png'
  ) {
    throw new Error('VSIX package does not declare the Norm extension and language icons');
  }
  const manifest = entries.get('extension.vsixmanifest').content.toString('utf8');
  if (!manifest.includes(`Version="${version}"`) || manifest.includes('TargetPlatform=')) {
    throw new Error(`VSIX manifest is not universal version ${version}`);
  }
  for (const [index, target] of targets.entries()) {
    const embeddedEntry = entries.get(launcherEntries[index]);
    if (target !== 'win32-x64' && ((embeddedEntry.attributes >>> 16) & 0o111) === 0) {
      throw new Error(`VSIX embedded CLI is not executable: ${target}`);
    }
    const embeddedRuntime = entries.get(runtimeEntries[index]);
    if (target !== 'win32-x64' && ((embeddedRuntime.attributes >>> 16) & 0o111) === 0) {
      throw new Error(`VSIX embedded runtime is not executable: ${target}`);
    }
  }
  for (const [entryName, sources] of shipped) {
    const embeddedHash = createHash('sha256').update(entries.get(entryName).content).digest('hex');
    for (const source of sources) {
      const expectedHash = createHash('sha256').update(readFileSync(source)).digest('hex');
      if (embeddedHash !== expectedHash) {
        throw new Error(`VSIX embedded runtime hash mismatch: ${entryName}`);
      }
    }
  }
  const embedded = join(directory, 'embedded', 'bin');
  await extractPrefix(vsix, `extension/bin/${hostTarget}/norm/`, join(embedded, hostTarget, 'norm'));
  if (shared.size) {
    await extractPrefix(vsix, 'extension/bin/shared/lib/', join(embedded, 'shared', 'lib'));
  }
  const launcher = join(embedded, hostTarget, targetLauncher(hostTarget));
  chmodSync(launcher, 0o755);
  verifyCliVersion(launcher, version);
} finally {
  rmSync(directory, { recursive: true, force: true });
}
console.log(`Universal VSIX verified with all embedded Norm ${version} CLIs.`);

function readEntries(path, names, forbiddenPrefixes) {
  return new Promise((resolvePromise, reject) => {
    yauzl.open(path, { lazyEntries: true }, (openError, archive) => {
      if (openError) return reject(openError);
      const expected = new Set(names);
      const result = new Map();
      let forbiddenEntry;
      archive.on('error', reject);
      archive.on('entry', (entry) => {
        if (forbiddenPrefixes.some((prefix) => entry.fileName.startsWith(prefix))) {
          forbiddenEntry = entry.fileName;
        }
        if (!expected.has(entry.fileName)) {
          if (/^extension\/bin\/(?:[^/]+\/norm|shared)\/lib\/[^/]+\.jar$/.test(entry.fileName)) {
            return reject(new Error(`Unexpected VSIX runtime library: ${entry.fileName}`));
          }
          return archive.readEntry();
        }
        if (result.has(entry.fileName)) return reject(new Error(`Duplicate VSIX entry: ${entry.fileName}`));
        archive.openReadStream(entry, (streamError, stream) => {
          if (streamError) return reject(streamError);
          const chunks = [];
          stream.on('data', (chunk) => chunks.push(chunk));
          stream.on('error', reject);
          stream.on('end', () => {
            result.set(entry.fileName, {
              content: Buffer.concat(chunks),
              attributes: entry.externalFileAttributes,
            });
            archive.readEntry();
          });
        });
      });
      archive.on('end', () => {
        if (forbiddenEntry) {
          return reject(new Error(`VSIX contains forbidden release entry: ${forbiddenEntry}`));
        }
        const missing = names.filter((name) => !result.has(name));
        if (missing.length > 0) return reject(new Error(`VSIX is missing: ${missing.join(', ')}`));
        resolvePromise(result);
      });
      archive.readEntry();
    });
  });
}
