import test from 'node:test';
import assert from 'node:assert/strict';
import {build} from 'esbuild';
const compiled=await build({entryPoints:[new URL('../vendor/cloud-runtime/src/protocol/pull-request.ts',import.meta.url).pathname],bundle:true,platform:'node',format:'esm',write:false});
const {pullRequestReferences}=await import('data:text/javascript;base64,'+Buffer.from(compiled.outputFiles[0].text).toString('base64'));
const url='https://github.com/LodyAI/Lody/pull/7';
const project=(status,m,meta)=>pullRequestReferences([{url,status}],{[url]:{s:'p',m}},meta)[0];
test('the merge-queue state reaches native only on an open PR',()=>{
 assert.equal(project('open','q').merge,'q');
 assert.equal(project('open','q').status,'open');
 assert.equal(project('merged','q').merge,undefined);
 assert.equal(project('closed','q').merge,undefined);
 assert.equal(project('draft','q').merge,undefined);
 // A lifecycle register that has already seen the merge wins over the poller's stale `q`.
 const merged={'prLifecycle:webhook:https://github.com/lodyai/lody/pull/7':{s:'merged',u:2}};
 assert.deepEqual([project('open','q',merged).status,project('open','q',merged).merge],['merged',undefined]);
 assert.equal(project('open','c').merge,'c');
 assert.equal(project('open','z').merge,undefined);
});
