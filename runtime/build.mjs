import { verifySnapshot } from './snapshot.mjs';
import { buildMarkdownRepair } from './src/markdown-repair.mjs';
import { buildMermaidRender } from './src/mermaid-render.mjs';
import { buildGenuiRender } from './src/genui-render.mjs';
import { loadBackendConfig } from '../../backend-config.mjs';
await verifySnapshot();
import { observeReceipts } from './src/streams-hooks.mjs';
import { build } from 'esbuild';
import { mkdir, readFile, writeFile, readdir, copyFile, rm } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const root = path.dirname(fileURLToPath(import.meta.url));
const backends = loadBackendConfig();
// Production backends carry the route selector; each Streams grant decides whether it routes.
const routes = backends.STORAGE_SUFFIX === '';
const output = path.resolve(root,'../app/build/generated/runtime');
const preludeBuild = await build({entryPoints:[path.join(root,'src/prelude.mjs')],bundle:true,format:'iife',platform:'browser',target:'chrome100',write:false});
const prelude = preludeBuild.outputFiles[0].text;
const documents={main:'DataRuntime.html',debug:'DebugRuntime.html',network:'NetworkRuntime.html'};
for (const variant of Object.keys(documents)) {
  const result = await build({entryPoints:[path.join(root,`src/${variant}.mjs`)], bundle:true,format:'esm',platform:'browser',target:'chrome100',write:false,
    // The worker origin the runtime's server clock reads (`/api/time`), from the shared backend config.
    define:{LODY_ANDROID_STREAMS_ROUTES:JSON.stringify(routes),LODY_MOBILE_VERSION:JSON.stringify(process.env.LODY_MOBILE_VERSION ?? ''),LODY_MOBILE_STORAGE_SUFFIX:JSON.stringify(backends.STORAGE_SUFFIX),LODY_MOBILE_WORKER_URL:JSON.stringify(backends.CF_WORKER_URL),LODY_MOBILE_STREAMS_WS:JSON.stringify(backends.LORO_STREAMS_WS_ENABLED==='1')},
    loader:{'.wasm':'binary'},
    plugins:[{name:'inline-loro-wasm',setup(b){
      if (routes && variant === 'network') {
        // read-access already sets Android headers after authorizing the request.
        // Retain byte metering without adding iOS headers or preflighting GET /ds/ws.
        b.onLoad({filter:/vendor\/cloud-runtime\/src\/runtime\/index\.ts$/},async ({path:file})=>{
          const source=await readFile(file,'utf8');
          const anchor='installFetchIngressMeter(networkIngress, streamsOrigins);';
          if(source.split(anchor).length!==2)throw Error('Unexpected network ingress hook');
          return {contents:source.replace(anchor,'installFetchIngressMeter(networkIngress);'),loader:'ts'};
        });
        b.onLoad({filter:/streams-routes\.ts$/},async ({path:file})=>({
          contents:"import { rawFetch as fetch, RawSocket as WebSocket } from 'lody:raw-network';\n"+await readFile(file,'utf8'),loader:'ts'
        }));
        b.onResolve({filter:/^lody:raw-network$/},()=>({path:path.join(root,'src/streams-pilot.mjs')}));
        b.onLoad({filter:/streams-client\/dist\/ws-multiplexer-[^/]+\.js$/},async ({path:file})=>({
          contents:observeReceipts(await readFile(file,'utf8')),loader:'js'
        }));
      }
      b.onResolve({filter:/^loro-crdt(?:\/base64)?$/},()=>({path:path.join(root,'src/loro-wasm.mjs')}));
      b.onResolve({filter:/^@loro-dev\/flock-wasm$/},()=>b.resolve('@loro-dev/flock-wasm/base64',{resolveDir:root,kind:'import-statement'}));
    }}]});
  const dir=path.join(output,variant==='network'?'main':variant,'runtime');await mkdir(dir,{recursive:true});
  const script=result.outputFiles[0].text.replaceAll('</script','<\\/script');
  // Offline probe: no network access, external scripts or frames.
  const html=`<!doctype html><meta charset="utf-8"><title>Lody Runtime</title><meta http-equiv="Content-Security-Policy" content="default-src 'none'; connect-src ${variant==='network'?`__LODY_STREAM_ORIGIN__ ${new URL(backends.CF_WORKER_URL).origin}`:"'none'"}; script-src 'unsafe-inline' 'wasm-unsafe-eval'; base-uri 'none'; form-action 'none'"><script>${prelude}</script><script type="module">${script}</script>`;
  await writeFile(path.join(dir,documents[variant]),html);
}
const licenses=path.join(output,'main/runtime/licenses');await rm(licenses,{recursive:true,force:true});await mkdir(licenses,{recursive:true});
await copyFile(path.join(root,'vendor/cloud-runtime/LICENSE'),path.join(licenses,'CloudRuntime-LICENSE.txt'));
const bundledLicenses=path.join(root,'vendor/cloud-runtime/licenses');
for (const name of await readdir(bundledLicenses))
  await copyFile(path.join(bundledLicenses,name),path.join(licenses,name));
const lock=JSON.parse(await readFile(path.join(root,'package-lock.json')));
const inventory=[];
for (const [location, info] of Object.entries(lock.packages)) {
 if (!location || info.dev || info.devOptional) continue;
 const name=info.name ?? location.split('node_modules/').at(-1);
 const version=info.version;
 const dir=path.join(root,location);
 const file=(await readdir(dir)).find(name=>/^LICENSE(?:\.|$)/i.test(name));
 // These Loro Team packages declare MIT but their npm tarballs omit the text;
 // these are the canonical notices for those reviewed upstream packages.
 const fallbackLicenses = {
   '@ipld/dag-cbor@10.0.2': path.join(root, 'vendor/licenses/ipld-dag-cbor-10.0.2-LICENSE.txt'),
   'loro-adaptors@0.6.1': path.join(root, 'vendor/licenses/loro-adaptors-0.6.1-LICENSE.txt'),
   'loro-mirror@2.3.2': path.join(root, 'vendor/licenses/loro-mirror-2.3.2-LICENSE.txt'),
   'loro-protocol@0.3.0': path.join(root, 'vendor/licenses/loro-protocol-0.3.0-LICENSE.txt'),
   'loro-repo@0.29.2': path.join(root, 'vendor/licenses/loro-repo-0.29.2-LICENSE.txt'),
   'loro-websocket@0.6.2': path.join(root, 'vendor/licenses/loro-websocket-0.6.2-LICENSE.txt'),
 };
 const fallback = fallbackLicenses[`${name}@${version}`];
 if(!file&&!fallback) throw Error(`Missing license: ${name}@${version}`);
 const text=await readFile(file?path.join(dir,file):fallback);
 await writeFile(path.join(licenses,name.replaceAll('/','-')+'-'+version+'-LICENSE.txt'),text);
 inventory.push({name,version,licenseSha256:createHash('sha256').update(text).digest('hex')});
}
await writeFile(path.join(licenses,'dependencies.json'),JSON.stringify(inventory,null,2)+'\n');
// Streaming-Markdown repair for the chat renderer (QuickJS). Its remend license is in the inventory above.
const markdown=path.join(output,'main/markdown');await mkdir(markdown,{recursive:true});
await writeFile(path.join(markdown,'MarkdownRepair.js'),await buildMarkdownRepair());
// Mermaid diagrams for the chat renderer (QuickJS, Pele). Its license is in the inventory above.
await writeFile(path.join(markdown,'MermaidRender.js'),await buildMermaidRender());
// GenUI interactive surfaces for the chat renderer (QuickJS, @lody/genui + acorn/acorn-jsx).
await writeFile(path.join(markdown,'GenuiRender.js'),await buildGenuiRender());
console.log('Generated release and debug runtime assets with dependency licenses.');

await writeFile(path.join(output,'debug/runtime/MismatchRuntime.html'),`<!doctype html><script>LodyHost.postMessage(JSON.stringify({type:'hostReady',protocol:2,capabilities:['ping']}))</script>`);
