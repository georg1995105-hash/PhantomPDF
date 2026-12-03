// Generates runtime-only, version-locked Office assets. No runtime downloads.
import {mkdir, rm, cp, readdir, copyFile, readFile, writeFile} from 'node:fs/promises';
import {resolve, dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
if (!process.argv[2]) throw new Error('Usage: node prepare.mjs <generated assets dir>');
const output = resolve(process.argv[2], 'office', 'vendor');
await rm(output, {recursive:true, force:true});
await mkdir(output, {recursive:true});
async function copyPackage(name, dest) {
  const source = join(here, 'node_modules', '@silurus', name);
  await mkdir(dest,{recursive:true});
  for (const entry of await readdir(join(source, 'dist'), {withFileTypes:true})) {
    if (entry.name === 'types' || entry.name === 'node.mjs' || entry.name.endsWith('.d.ts')) continue;
    await cp(join(source, 'dist', entry.name), join(dest, entry.name), {recursive:true});
  }
  for (const name of ['LICENSE', 'THIRD_PARTY_NOTICES.md']) {
    await copyFile(join(source, name), join(dest, name));
  }
}
await copyPackage('ooxml', output);
async function copyCompanion(packageName, folder) {
  const dest = join(output, folder);
  await copyPackage(packageName, dest);
  // Resolve one pinned bare companion specifier to its bundled, same-origin path.
  // No runtime import maps, CDN imports, or inline scripts.
  let rewrites=0;
  for (const f of await readdir(dest)) {
    if (!/\.(mjs|js)$/.test(f)) continue;
    const target=join(dest,f);
    const code=await readFile(target,'utf8');
    if (code.includes('"@silurus/ooxml/internal/companion"')) {
      const replaced=code.replaceAll('"@silurus/ooxml/internal/companion"','"../internal-companion.mjs"');
      await writeFile(target,replaced,'utf8');
      rewrites++;
    }
  }
  if (rewrites !== 1) throw new Error('Unexpected companion dependency structure: '+packageName);
}
await copyCompanion('ooxml-opendocument', 'odf');
await copyCompanion('ooxml-legacy-office', 'legacy');
