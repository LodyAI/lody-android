import test from 'node:test';
import assert from 'node:assert/strict';
import {createReadAccess} from '../src/read-access.mjs';
import {decodeClientFrame,encodeClientFrame,encodeServerFrame,probeDsWebSocket} from '@loro-dev/streams-client';
const config={gatewayBaseUrl:'https://streams.example.org',workspaceId:'workspace'};
test('closing a session or backgrounding does not report a network outage',async()=>{
 for(const cancel of ['session','background']) {
  const events=[];
  const access=createReadAccess(request=>new Promise((resolve,reject)=>{
   request.signal.addEventListener('abort',()=>reject(request.signal.reason),{once:true});
  }),event=>events.push(event));
  access.configure(config);
  const controller=new AbortController();
  const pending=access.fetch('https://streams.example.org/ds/lody/workspace%3As%3Asession-1',{signal:controller.signal});
  if(cancel==='session')controller.abort(new Error('session_closed'));
  else access.setActive(false);
  await assert.rejects(pending);
  assert.deepEqual(events,[],cancel);
 }
});
test('transport failures still report offline, even when named AbortError without cancellation',async()=>{
 for(const error of [new TypeError('network failed'),new DOMException('transport aborted','AbortError')]) {
  const events=[];
  const access=createReadAccess(async()=>{throw error},event=>events.push(event));
  access.configure(config);
  await assert.rejects(access.fetch('https://streams.example.org/ds/lody/workspace%3Ameta'),value=>value===error);
  assert.deepEqual(events,[{type:'networkStatus',status:'unavailable'}]);
 }
});
test('empty long-poll responses preserve cursor headers without constructing a forbidden body',async()=>{
 const events=[];
 let canceled=0;
 for (const status of [204,205,304]) {
  // A transport can expose an empty stream even for a null-body status.
  const access=createReadAccess(async()=>({
   status,statusText:'',headers:new Headers({'Stream-Next-Offset':'42'}),
   body:new ReadableStream({cancel(){canceled++;}}),
  }),event=>events.push(event));
  access.configure(config);
  for(let i=0;i<40;i++) {
   const response=await access.fetch('https://streams.example.org/ds/lody/workspace%3Ameta?live=long-poll');
   assert.equal(response.status,status);
   assert.equal(response.headers.get('Stream-Next-Offset'),'42');
   assert.equal(response.body,null);
   assert.equal(await response.text(),'');
  }
 }
 assert.equal(canceled,120);
 assert.deepEqual(events,[]);
});
test('only scoped catalog reads reach fetch, with cookies and redirects disabled',async()=>{
 const calls=[];const access=createReadAccess(async(request)=>{calls.push(request);return new Response('ok')});
 access.configure(config);
 const result=await access.fetch('https://streams.example.org/ds/lody/workspace%3Ameta/bootstrap');
 assert.equal(await result.text(),'ok');assert.equal(calls[0].redirect,'error');assert.equal(calls[0].credentials,'omit');
 for (const url of ['https://evil.example.org/ds/lody/workspace%3Ameta','https://streams.example.org/ds/lody/other%3Ameta','https://streams.example.org/ds/lody/workspace%3Arpc','https://streams.example.org/script.js']) {
  await assert.rejects(access.fetch(url),/network_denied/);
 }
 await assert.rejects(access.fetch('https://streams.example.org/ds/lody/workspace%3Amf%3Amachine',{method:'PUT',body:'write'}),/network_denied/);
 assert.equal(calls.length,1);
});
test('background aborts active response bodies and defers new requests until foreground',async()=>{
 let captured, calls=0;
 const access=createReadAccess(async request=>{captured=request;calls++;return new Response('ok')});access.configure(config);
 const response=await access.fetch('https://streams.example.org/ds/lody/workspace%3Ameta');
 access.setActive(false);assert.equal(captured.signal.aborted,true);
 const next=access.fetch('https://streams.example.org/ds/lody/workspace%3Ameta');
 await Promise.resolve();assert.equal(calls,1);
 access.setActive(true);await (await next).text();assert.equal(calls,2);
 await response.body.cancel();
});

test('workspace session reads are allowed while other workspaces and deletes are denied',async()=>{
 const access=createReadAccess(async()=>new Response('session'));access.configure(config);
 assert.equal(await (await access.fetch('https://streams.example.org/ds/lody/workspace%3As%3Asession-1/bootstrap')).text(),'session');
 await assert.rejects(access.fetch('https://streams.example.org/ds/lody/other%3As%3Asession-1'),/network_denied/);
 await assert.rejects(access.fetch('https://streams.example.org/ds/lody/workspace%3As%3Asession-1',{method:'DELETE',body:'write'}),/network_denied/);
});

test('Roost 0.5.0 :sh: streams allow bidirectional CRUD without /bootstrap, DELETE, lody-rh, or lody-ec',async()=>{
 const access=createReadAccess(async()=>new Response('roost history'));
 access.configure({gatewayBaseUrl:'https://api.streams.example.org',workspaceId:'workspace',shardHostSuffix:'streams.example.org'});
 const streamUrl=(origin,stream,suffix='')=>`${origin}/ds/lody/${encodeURIComponent(stream)}${suffix}`;
 for(const [origin,method] of [
  ['https://api.streams.example.org','GET'],
  ['https://api.streams.example.org','HEAD'],
  ['https://api.streams.example.org','PUT'],
  ['https://api.streams.example.org','POST'],
  ['https://write-d.streams.example.org','POST'],
  ['https://control-a.streams.example.org','GET'],
 ]) {
  assert.equal(await (await access.fetch(streamUrl(origin,'workspace:sh:session-1'),{method})).text(),'roost history',`${origin} ${method}`);
 }
 await assert.rejects(access.fetch(streamUrl('https://api.streams.example.org','workspace:sh:session-1','/bootstrap')),/network_denied/);
 await assert.rejects(access.fetch(streamUrl('https://api.streams.example.org','workspace:sh:session-1'),{method:'DELETE'}),/network_denied/);
 await assert.rejects(access.fetch(streamUrl('https://api.streams.example.org','other:sh:session-1')),/network_denied/);
 await assert.rejects(access.fetch(streamUrl('https://evil.example.org','workspace:sh:session-1')),/network_denied/);
 // Legacy lody-rh and E2EE lody-ec buckets stay denied.
 const legacyUrl='https://api.streams.example.org/ds/lody-rh/'+encodeURIComponent('workspace:rh:machine:session:'+('A'.repeat(43))+':root');
 await assert.rejects(access.fetch(legacyUrl,{headers:{Authorization:'Bearer token'}}),/network_denied/);
 const e2eeUrl='https://api.streams.example.org/ds/lody-ec/'+encodeURIComponent('workspace:sh:session-1');
 await assert.rejects(access.fetch(e2eeUrl,{headers:{Authorization:'Bearer token'}}),/network_denied/);
});

test('HTTP 403 space_read_only does not trigger authorization_required while auth 401/403 still do',async()=>{
 const events=[];
 let nextStatus=403, nextHeaders={'stream-error-code':'space_read_only'};
 const access=createReadAccess(async()=>new Response('',{status:nextStatus,headers:nextHeaders}),event=>events.push(event));
 access.configure(config);
 const url='https://streams.example.org/ds/lody/workspace%3Ash%3Asession-1';
 const ro=await access.fetch(url,{method:'POST',body:'frame'});
 assert.equal(ro.status,403);
 assert.deepEqual(events,[],'403 space_read_only keeps workspace reads alive');
 nextHeaders={};
 const forbidden=await access.fetch(url);
 assert.equal(forbidden.status,403);
 assert.deepEqual(events,[{type:'networkStatus',status:'authorization_required'}]);
 nextStatus=401;
 const unauthorized=await access.fetch(url);
 assert.equal(unauthorized.status,401);
 assert.equal(events.length,2);
});

test('creation permissions stay inside workspace and separate stream purposes', async()=>{
 const access=createReadAccess(async()=>new Response('ok'));access.configure(config);
 for(const [stream,method] of [['workspace:mf:m','POST'],['workspace:meta','POST'],['workspace:s:s1','PUT'],['workspace:s:s1','POST'],['workspace:rpc:req:m','POST'],['workspace:rpc:res:m:r','PUT'],['workspace:rpc:res:m:r','GET'],['workspace:wf:workspace','GET'],['workspace:wf:workspace','POST'],['workspace:wf:workspace','PUT'],['workspace:shortcut-index','GET'],['workspace:shortcut-index','POST'],['workspace:shortcut-index','PUT'],['workspace:shortcut:doc-1','GET'],['workspace:shortcut:doc-1','POST'],['workspace:shortcut:doc-1','PUT']])assert.equal(await(await access.fetch('https://streams.example.org/ds/lody/'+encodeURIComponent(stream),{method})).text(),'ok');
 for(const [stream,method] of [['other:s:s1','POST'],['workspace:mf:m','PUT'],['workspace:mf:m','DELETE'],['other:mf:m','POST'],['workspace:meta','PUT'],['workspace:rpc:req:m','GET'],['workspace:rpc:res:m:r','POST'],['workspace:s:s1/bootstrap','POST'],['workspace:wf:workspace','DELETE'],['other:wf:workspace','GET'],['workspace:wf:other','GET'],['other:shortcut-index','GET'],['workspace:shortcut-index','DELETE'],['other:shortcut:doc-1','PUT'],['workspace:shortcut:doc-1','DELETE'],['shortcut-index:workspace:u1:private','GET'],['shortcut-index:workspace:u1:workspace','GET'],['shortcut-body:doc-1','GET'],['shortcut-index:other:u1:private','GET'],['shortcut-index:workspace:u1:public','GET'],['shortcut-index:workspace:u1:workspace','POST'],['shortcut-index:workspace:u1:private','PUT'],['shortcut-body:doc-1','POST'],['shortcut-body:doc-1','PUT'],['shortcut-body:doc-1','DELETE']])await assert.rejects(access.fetch('https://streams.example.org/ds/lody/'+encodeURIComponent(stream),{method}),/network_denied/);
 access.setActive(false);await assert.rejects(access.fetch('https://streams.example.org/ds/lody/workspace%3As%3As1',{method:'POST'}),/inactive_write/);
});

test('schedule streams: the registry and one schedule doc are created, read and appended inside the workspace',async()=>{
 const access=createReadAccess(async()=>new Response('ok'));access.configure(config);
 for(const [stream,method] of [['workspace:sr','GET'],['workspace:sr','POST'],['workspace:sr','PUT'],['workspace:sr/bootstrap','GET'],['workspace:schedule:s1','PUT'],['workspace:schedule:s1','POST'],['workspace:schedule:s1','GET']])assert.equal(await(await access.fetch('https://streams.example.org/ds/lody/'+encodeURIComponent(stream).replace('%2F','/'),{method})).text(),'ok');
 for(const [stream,method] of [['workspace:sr','DELETE'],['other:sr','GET'],['other:schedule:s1','PUT'],['workspace:schedule:s1','DELETE'],['workspace:schedule:a:b','PUT'],['workspace:schedule:s1/bootstrap','POST']])await assert.rejects(access.fetch('https://streams.example.org/ds/lody/'+encodeURIComponent(stream).replace('%2F','/'),{method}),/network_denied/);
});

test('today streams: workspace-scoped daily note streams allow reads and writes including encoded local user ids',async()=>{
 const access=createReadAccess(async()=>new Response('ok'));access.configure(config);
 const localUser=encodeURIComponent('local:abc');
 const urlFor=(stream,suffix='')=>'https://streams.example.org/ds/lody/'+encodeURIComponent(stream)+suffix;
 for(const [stream,suffix,method] of [
  [`workspace:td:${localUser}:2026-11-30`,'','GET'],
  [`workspace:td:${localUser}:2026-11-30`,'','HEAD'],
  [`workspace:td:${localUser}:2026-11-30`,'','PUT'],
  [`workspace:td:${localUser}:2026-11-30`,'','POST'],
  [`workspace:td:${localUser}:2026-11-30`,'/bootstrap','GET'],
  ['workspace:td:user-1:2026-01-05','','POST'],
 ]) assert.equal(await(await access.fetch(urlFor(stream,suffix),{method})).text(),'ok',`${stream}${suffix} ${method}`);
 for(const [stream,suffix,method] of [
  [`workspace:td:${localUser}:2026-11-30`,'','DELETE'],
  [`workspace:td:${localUser}:2026-11-30`,'/bootstrap','POST'],
  [`other:td:${localUser}:2026-11-30`,'','GET'],
  [`other:td:${localUser}:2026-11-30`,'','PUT'],
  ['workspace:td:local:abc:2026-11-30','','GET'],
  ['workspace:td:user-1:2026-11-3','','GET'],
  ['workspace:td::2026-11-30','','GET'],
 ]) await assert.rejects(access.fetch(urlFor(stream,suffix),{method}),/network_denied/,`${stream}${suffix} ${method}`);
});

test('the guarded fetch forwards a caller abort by hand and unhooks it when the request ends',async()=>{
 // Without AbortSignal.any (WebView before 116) and without leaving a listener per request on the
 // caller's signal: a fallback any would keep one for that signal's whole life.
 const native=AbortSignal.any;delete AbortSignal.any;
 const added=new Set();
 const add=EventTarget.prototype.addEventListener, remove=EventTarget.prototype.removeEventListener;
 const ours=listener=>typeof listener==='function' && String(listener).includes('original.signal.reason');
 EventTarget.prototype.addEventListener=function(type,listener,options){if(type==='abort'&&ours(listener))added.add(listener);return add.call(this,type,listener,options);};
 EventTarget.prototype.removeEventListener=function(type,listener,options){if(type==='abort')added.delete(listener);return remove.call(this,type,listener,options);};
 try {
  let release;
  const access=createReadAccess(request=>new Promise((resolve,reject)=>{
   request.signal.addEventListener('abort',()=>reject(request.signal.reason),{once:true});
   release=()=>resolve(new Response('done'));
  }));
  access.configure(config);
  const caller=new AbortController();
  const url='https://streams.example.org/ds/lody/workspace%3Ameta';
  // Completed: the forwarding listener is gone.
  const done=access.fetch(url,{signal:caller.signal});
  await Promise.resolve();release();
  assert.equal(await (await done).text(),'done');
  assert.equal(added.size,0);
  // In flight: a caller abort still reaches the request.
  const pending=access.fetch(url,{signal:caller.signal});
  caller.abort(new Error('session_closed'));
  await assert.rejects(pending,/session_closed/);
  assert.equal(added.size,0);
 } finally {
  EventTarget.prototype.addEventListener=add;EventTarget.prototype.removeEventListener=remove;
  AbortSignal.any=native;
 }
});

test('only the exact credential-free server time read leaves the stream gateway',async()=>{
 const seen=[];
 const access=createReadAccess(async request=>{seen.push([request.method,request.url,request.credentials,request.redirect]);return new Response('{"serverTime":5}');},()=>{},{timeUrl:'https://worker.example.org/api/time'});
 access.configure(config);
 assert.equal(await (await access.fetch('https://worker.example.org/api/time')).text(),'{"serverTime":5}');
 assert.deepEqual(seen,[['GET','https://worker.example.org/api/time','omit','error']]);
 for(const [url,init] of [['https://worker.example.org/api/time?x=1'],['https://worker.example.org/api/other'],['https://evil.example.org/api/time'],['https://worker.example.org/api/time',{method:'POST',body:'x'}]])
  await assert.rejects(access.fetch(url,init),/network_denied/,url);
 // Suspended hosts make no reads, this one included.
 access.setActive(false);
 await assert.rejects(access.fetch('https://worker.example.org/api/time'),/inactive_read/);
 assert.throws(()=>createReadAccess(async()=>new Response(''),()=>{},{timeUrl:'http://worker.example.org/api/time'}),/network_denied/);
});

// The gated loro-ds-v1 socket over a synthetic native WebSocket.
function socketAccess() {
 const natives=[];
 class NativeWebSocket {
  constructor(url,protocols){this.url=url;this.protocols=protocols;this.protocol='loro-ds-v1.1';this.sent=[];this.closed=undefined;natives.push(this);}
  send(data){this.sent.push(data);}
  close(code,reason){this.closed={code,reason};this.onclose?.({code});}
 }
 const requests=[];
 const access=createReadAccess(async request=>{requests.push(request);return new Response(null,{status:426,headers:{'Sec-WebSocket-Protocol':'loro-ds-v1.1'}});},()=>{},{NativeWebSocket});
 access.configure(config);
 return {access,natives,requests};
}
const frame=value=>encodeClientFrame(value,true);
test('the Streams socket carries exactly the reads and appends the HTTP gate allows',()=>{
 const octet='application/octet-stream';
 const permitted=[
  {type:'auth',reqId:1,token:'grant'},
  {type:'ping',seq:1n},
  {type:'join',alias:1,stream:'lody/workspace:meta',offsetMode:'numeric',offset:5n,noEcho:false},
  {type:'join',alias:2,stream:'lody/workspace:s:session-1',offsetMode:'tail',noEcho:false},
  // Session streams may be created over HTTP (PUT), so a creating JOIN is the same permission.
  {type:'join',alias:3,stream:'lody/workspace:s:session-2',offsetMode:'tail',noEcho:false,createIfNotFound:true,contentType:octet},
  // Roost 0.5.0 `:sh:` streams allow JOIN (including createIfNotFound) and APPEND.
  {type:'join',alias:6,stream:'lody/workspace:sh:session-1',offsetMode:'tail',noEcho:false,createIfNotFound:true,contentType:octet},
  {type:'append',reqId:5,alias:6,contentType:octet,payload:new Uint8Array([1])},
  {type:'append',reqId:2,stream:'lody/workspace:meta',contentType:octet,payload:new Uint8Array([1])},
  {type:'append',reqId:3,alias:2,contentType:octet,payload:new Uint8Array([1])},
  {type:'append',reqId:4,stream:'lody/workspace:rpc:req:machine-1',contentType:'application/json',payload:new TextEncoder().encode('{}')},
  {type:'eph_join',alias:4,baseAlias:1,channel:'presence',noEcho:false},
  {type:'eph_join',alias:5,stream:'lody/workspace:meta',channel:'presence',noEcho:false},
  {type:'eph_join',alias:7,baseAlias:1,channel:'prompt-suggestions',noEcho:false},
  {type:'eph_join',alias:8,stream:'lody/workspace:meta',channel:'prompt-suggestions',noEcho:false},
  {type:'leave',alias:1},
 ];
 const {access,natives}=socketAccess();
 const socket=new access.WebSocket('wss://streams.example.org/ds/ws',['loro-ds-v1.1']);
 for(const value of permitted)socket.send(frame(value));
 assert.equal(natives[0].sent.length,permitted.length);
 assert.equal(natives[0].closed,undefined);
 const denied=[
  [],
  [{type:'join',alias:3,stream:'lody/other:meta',offsetMode:'tail',noEcho:false}],
  [{type:'join',alias:3,stream:'lody/workspace:rpc:req:machine-1',offsetMode:'tail',noEcho:false}],
  [{type:'join',alias:3,stream:'other/workspace:meta',offsetMode:'tail',noEcho:false}],
  [{type:'join',alias:3,stream:'lody-rh/workspace:rh:m:s',offsetMode:'tail',noEcho:false}],
  [{type:'join',alias:3,stream:'lody-ec/workspace:sh:s1',offsetMode:'tail',noEcho:false}],
  [{type:'join',alias:3,stream:'lody/other:sh:s1',offsetMode:'tail',noEcho:false}],
  // `:meta` is never created over HTTP.
  [{type:'join',alias:3,stream:'lody/workspace:meta',offsetMode:'tail',noEcho:false,createIfNotFound:true,contentType:octet}],
  [{type:'append',reqId:2,stream:'lody/other:meta',contentType:octet,payload:new Uint8Array([1])}],
  // Reply streams are created and read, never appended by this runtime.
  [{type:'append',reqId:2,stream:'lody/workspace:rpc:res:machine-1:reply-1',contentType:octet,payload:new Uint8Array([1])}],
  [{type:'append',reqId:2,stream:'shortcut-body:doc-1',contentType:octet,payload:new Uint8Array([1])}],
  [{type:'append',reqId:2,alias:9,contentType:octet,payload:new Uint8Array([1])}],
  [{type:'join',alias:2,stream:'lody/workspace:rpc:res:machine-1:reply-1',offsetMode:'tail',noEcho:false},{type:'leave',alias:2},{type:'append',reqId:3,alias:2,contentType:octet,payload:new Uint8Array([1])}],
  [{type:'eph_join',alias:4,stream:'lody/workspace:meta',channel:'typing',noEcho:false}],
  [{type:'eph_join',alias:4,stream:'lody/workspace:s:session-1',channel:'presence',noEcho:false}],
  [{type:'eph_join',alias:4,stream:'lody/workspace:s:session-1',channel:'prompt-suggestions',noEcho:false}],
  [{type:'eph_pub',stream:'lody/workspace:meta',channel:'presence',payload:new Uint8Array([1])}],
  [{type:'eph_pub',stream:'lody/workspace:meta',channel:'prompt-suggestions',payload:new Uint8Array([1])}],
 ];
 for(const sequence of denied.slice(1)){
  const {access,natives}=socketAccess();
  const socket=new access.WebSocket('wss://streams.example.org/ds/ws',['loro-ds-v1.1']);
  const last=sequence.at(-1);
  for(const value of sequence.slice(0,-1))socket.send(frame(value));
  assert.throws(()=>socket.send(frame(last)),/network_denied/,JSON.stringify(last,(_,v)=>typeof v==='bigint'?String(v):v));
  assert.equal(natives[0].sent.length,sequence.length-1);
  assert.equal(natives[0].closed?.code,4000);
 }
 const text=socketAccess();
 const plain=new text.access.WebSocket('wss://streams.example.org/ds/ws',['loro-ds-v1.1']);
 assert.throws(()=>plain.send('{"type":"join"}'),/network_denied/);
 assert.throws(()=>plain.send(new Uint8Array([0xff,0,1])),/network_denied/);
});
test('Streams sockets reach only the grant origin and close on suspension or a scope change',()=>{
 const {access,natives}=socketAccess();
 for(const url of ['ws://streams.example.org/ds/ws','wss://other.example.org/ds/ws','wss://streams.example.org/ds/lody','wss://streams.example.org/ds/ws?token=x','wss://user@streams.example.org/ds/ws'])
  assert.throws(()=>new access.WebSocket(url,['loro-ds-v1.1']),/network_denied/,url);
 assert.equal(natives.length,0);
 new access.WebSocket('wss://streams.example.org/ds/ws',['loro-ds-v1.1']);
 access.setActive(false);
 assert.deepEqual(natives[0].closed,{code:4000,reason:'runtime_suspended'});
 assert.throws(()=>new access.WebSocket('wss://streams.example.org/ds/ws',['loro-ds-v1.1']),/inactive_socket/);
 access.setActive(true);
 new access.WebSocket('wss://streams.example.org/ds/ws',['loro-ds-v1.1']);
 access.configure({gatewayBaseUrl:'https://streams.example.org',workspaceId:'next'});
 assert.deepEqual(natives[1].closed,{code:4000,reason:'scope_changed'});
});
test('the credential-free WebSocket probe is readable only when the socket is enabled',async()=>{
 const {access,requests}=socketAccess();
 const probe=await probeDsWebSocket('https://streams.example.org/ds/lody/workspace%3Ameta',{fetch:access.fetch});
 assert.equal(probe.supported,true);
 assert.equal(probe.protocol,'loro-ds-v1.1');
 assert.equal(probe.status,426);
 assert.equal(requests.length,1);
 assert.equal(requests[0].url,'https://streams.example.org/ds/ws');
 assert.equal(requests[0].method,'GET');
 assert.equal(requests[0].credentials,'omit');
 assert.equal(requests[0].redirect,'error');
 assert.deepEqual([...requests[0].headers],[],'the native gate does not allow an OPTIONS preflight');
 await assert.rejects(access.fetch('https://streams.example.org/ds/ws',{method:'OPTIONS'}),/network_denied/);
 await assert.rejects(access.fetch('https://streams.example.org/ds/ws',{headers:{Authorization:'Bearer grant'}}),/network_denied/);
 await assert.rejects(access.fetch('https://streams.example.org/ds/ws?x=1'),/network_denied/);
 await assert.rejects(access.fetch('https://streams.example.org/ds/ws',{method:'POST'}),/network_denied/);
 const plain=createReadAccess(async()=>new Response(null,{status:426}),()=>{});
 plain.configure(config);
 assert.equal(plain.WebSocket,undefined);
 await assert.rejects(plain.fetch('https://streams.example.org/ds/ws'),/network_denied/);
});
test('with WebSocket enabled, ordinary Streams reads and appends still carry diagnostics',async()=>{
 const {access,requests}=socketAccess();
 const url='https://streams.example.org/ds/lody/workspace%3Ameta';
 await access.fetch(url);
 await access.fetch(url,{method:'POST',body:new Uint8Array([1])});
 assert.deepEqual(requests.map(request=>request.method),['GET','POST']);
 for(const request of requests) {
  assert.match(request.headers.get('X-Loro-Client'),/runtime=mobile;platform=android;/);
  assert.match(request.headers.get('X-Loro-Context'),/^entry=shared;action=sync;phase=initial;instance=[a-f0-9]{16}$/);
 }
});
test('validated shardHostSuffix admits only allowlisted shard origins for scoped /ds/lody requests',async()=>{
 const calls=[];
 const access=createReadAccess(async request=>{calls.push(request.url);return new Response('ok');},()=>{},{NativeWebSocket:class{}});
 access.configure({gatewayBaseUrl:'https://api.streams.example.org',workspaceId:'workspace',shardHostSuffix:'streams.example.org'});
 assert.equal(await (await access.fetch('https://control-a.streams.example.org/ds/lody/workspace%3Ameta/bootstrap')).text(),'ok');
 assert.equal(await (await access.fetch('https://write-d.streams.example.org/ds/lody/workspace%3As%3As1',{method:'POST'})).text(),'ok');
 assert.equal(await (await access.fetch('https://api-b.streams.example.org/ds/lody/workspace%3Amf%3Am1')).text(),'ok');
 assert.equal(await (await access.fetch('https://presence.streams.example.org/ds/lody/workspace%3Ameta?ephemeral=presence')).text(),'ok');
 assert.equal(await (await access.fetch('https://presence.streams.example.org/ds/lody/workspace%3Ameta?ephemeral=prompt-suggestions')).text(),'ok');
 await assert.rejects(access.fetch('https://presence.streams.example.org/ds/lody/workspace%3Ameta?ephemeral=presence',{method:'POST'}),/network_denied/);
 await assert.rejects(access.fetch('https://presence.streams.example.org/ds/lody/workspace%3Ameta?ephemeral=prompt-suggestions',{method:'POST'}),/network_denied/);
 await assert.rejects(access.fetch('https://evil-a.streams.example.org/ds/lody/workspace%3Ameta'),/network_denied/);
 await assert.rejects(access.fetch('https://control-a.streams.example.org/ds/lody/other%3Ameta'),/network_denied/);
 await assert.rejects(access.fetch('https://control-a.streams.example.org/ds/ws'),/network_denied/);
 assert.equal(calls.length,5);
 // Malformed shard suffixes (leading dot, single label, local) are ignored without opening extra origins.
 for(const bad of ['.streams.example.org','localhost','bad.local','bad..example.org','user@example.org']) {
  access.configure({gatewayBaseUrl:'https://api.streams.example.org',workspaceId:'workspace',shardHostSuffix:bad});
  await assert.rejects(access.fetch('https://control-a.streams.example.org/ds/lody/workspace%3Ameta'),/network_denied/,bad);
 }
});

// The vendored presence watcher, built with the switch on, through the gated socket.
test('machine presence joins through the gated socket read-only and releases it when stopped',async t=>{
 const {build}=await import('esbuild');
 const {mkdir,rm,writeFile}=await import('node:fs/promises');
 const {EphemeralStore}=await import('loro-crdt');
 const root=new URL('../',import.meta.url).pathname;
 const result=await build({absWorkingDir:root,entryPoints:['vendor/cloud-runtime/src/runtime/machine-presence.ts'],bundle:true,packages:'external',format:'esm',platform:'node',write:false,define:{LODY_MOBILE_STREAMS_WS:'true'}});
 const dir=`${root}node_modules/.cache/lody-android-tests`;await mkdir(dir,{recursive:true});
 const file=`${dir}/machine-presence-${process.pid}.mjs`;await writeFile(file,result.outputFiles[0].text);
 let watchMachinePresence;
 try{({watchMachinePresence}=await import(file));}finally{await rm(file,{force:true});}
 const sent=[], natives=[];
 class NativeWebSocket {
  constructor(url){this.url=url;this.protocol='loro-ds-v1.1';this.closed=false;natives.push(this);queueMicrotask(()=>this.onopen?.({}));}
  push(frame){const data=encodeServerFrame(frame,true).slice().buffer;queueMicrotask(()=>this.closed||this.onmessage?.({data}));}
  send(data){
   const frame=decodeClientFrame(data,true);sent.push(frame);
   if(frame.type==='auth')this.push({type:'auth_ok',reqId:frame.reqId,expiresAtUnixSec:BigInt(Math.floor(Date.now()/1000)+3600)});
   if(frame.type==='eph_join'){
    this.push({type:'eph_join_ok',alias:frame.alias});
    const store=new EphemeralStore(90000);
    store.set('machine-m1',{kind:'machine',machineId:'m1',instanceId:'i1',updatedAt:Date.now()});
    this.push({type:'eph_data',alias:frame.alias,isBootstrap:true,payload:store.encodeAll()});
    store.destroy();
   }
   if(frame.type==='leave')this.push({type:'left',alias:frame.alias,serverInitiated:false});
  }
  close(code){this.closed=true;this.onclose?.({code:code??1000});}
 }
 const requests=[];
 const access=createReadAccess(async request=>{requests.push(new URL(request.url));return new Response(null,{status:426,headers:{'Sec-WebSocket-Protocol':'loro-ds-v1.1'}});},()=>{},{NativeWebSocket});
 access.configure(config);
 const previous={fetch:globalThis.fetch,WebSocket:globalThis.WebSocket};
 // As network.mjs installs them.
 globalThis.fetch=access.fetch;globalThis.WebSocket=access.WebSocket;
 const published=[];
 const stop=watchMachinePresence('workspace',async()=>({token:'grant',gatewayBaseUrl:config.gatewayBaseUrl}),value=>published.push(value));
 t.after(()=>{stop();Object.assign(globalThis,previous);});
 for(let i=0;i<2000 && published.at(-1)?.state!=='live';i++)await new Promise(resolve=>setTimeout(resolve,0));
 assert.deepEqual(published.at(-1),{state:'live',onlineMachineIds:['m1']});
 assert.equal(natives[0].closed,false,'the gate permitted every presence frame');
 assert.deepEqual(sent.filter(frame=>frame.type.startsWith('eph')).map(frame=>[frame.type,frame.stream,frame.channel]),[['eph_join','lody/workspace:meta','presence']]);
 assert.deepEqual(requests.map(url=>url.pathname),[]);
 stop();
 for(let i=0;i<2000 && !natives[0].closed;i++)await new Promise(resolve=>setTimeout(resolve,0));
 assert.equal(natives[0].closed,true);
});

// The vendored prompt-suggestions watcher, built with the switch on, through the gated socket.
test('prompt suggestions join through the gated socket read-only, receive live updates, and release on stop',async t=>{
 const {build}=await import('esbuild');
 const {mkdir,rm,writeFile}=await import('node:fs/promises');
 const {EphemeralStore}=await import('loro-crdt');
 const root=new URL('../',import.meta.url).pathname;
 const result=await build({absWorkingDir:root,entryPoints:['vendor/cloud-runtime/src/runtime/prompt-suggestions.ts'],bundle:true,packages:'external',format:'esm',platform:'node',write:false,define:{LODY_MOBILE_STREAMS_WS:'true'}});
 const dir=`${root}node_modules/.cache/lody-android-tests`;await mkdir(dir,{recursive:true});
 const file=`${dir}/prompt-suggestions-${process.pid}.mjs`;await writeFile(file,result.outputFiles[0].text);
 let watchPromptSuggestions, promptSuggestionKey, PROMPT_SUGGESTION_TTL_MS;
 try{({watchPromptSuggestions,promptSuggestionKey,PROMPT_SUGGESTION_TTL_MS}=await import(file));}finally{await rm(file,{force:true});}
 const sent=[], natives=[];
 let activeAlias;
 class NativeWebSocket {
  constructor(url){this.url=url;this.protocol='loro-ds-v1.1';this.closed=false;natives.push(this);queueMicrotask(()=>this.onopen?.({}));}
  push(frame){const data=encodeServerFrame(frame,true).slice().buffer;queueMicrotask(()=>this.closed||this.onmessage?.({data}));}
  send(data){
   const frame=decodeClientFrame(data,true);sent.push(frame);
   if(frame.type==='auth')this.push({type:'auth_ok',reqId:frame.reqId,expiresAtUnixSec:BigInt(Math.floor(Date.now()/1000)+3600)});
   if(frame.type==='eph_join'){
    activeAlias=frame.alias;
    this.push({type:'eph_join_ok',alias:frame.alias});
    const store=new EphemeralStore(PROMPT_SUGGESTION_TTL_MS);
    store.set(promptSuggestionKey('m1','s1'),{machineId:'m1',sessionId:'s1',result:{type:'completed',text:'Run tests and check lint'}});
    this.push({type:'eph_data',alias:frame.alias,isBootstrap:true,payload:store.encodeAll()});
    store.destroy();
   }
   if(frame.type==='leave')this.push({type:'left',alias:frame.alias,serverInitiated:false});
  }
  close(code){this.closed=true;this.onclose?.({code:code??1000});}
 }
 const access=createReadAccess(async()=>new Response(null,{status:426,headers:{'Sec-WebSocket-Protocol':'loro-ds-v1.1'}}),()=>{},{NativeWebSocket});
 access.configure(config);
 const previous={fetch:globalThis.fetch,WebSocket:globalThis.WebSocket};
 globalThis.fetch=access.fetch;globalThis.WebSocket=access.WebSocket;
 const published=[];
 const stop=watchPromptSuggestions('workspace',async()=>({token:'grant',gatewayBaseUrl:config.gatewayBaseUrl}),value=>published.push(value));
 t.after(()=>{stop();Object.assign(globalThis,previous);});
 for(let i=0;i<2000 && (published.at(-1)?.length??0)===0;i++)await new Promise(resolve=>setTimeout(resolve,0));
 assert.deepEqual(published.at(-1),[{machineId:'m1',sessionId:'s1',text:'Run tests and check lint'}]);
 assert.equal(natives[0].closed,false);
 assert.deepEqual(sent.filter(frame=>frame.type.startsWith('eph')).map(frame=>[frame.type,frame.stream,frame.channel]),[['eph_join','lody/workspace:meta','prompt-suggestions']]);
 const nextStore=new EphemeralStore(PROMPT_SUGGESTION_TTL_MS);
 nextStore.set(promptSuggestionKey('m1','s2'),{machineId:'m1',sessionId:'s2',result:{type:'completed',text:'Commit the changes'}});
 natives[0].push({type:'eph_data',alias:activeAlias,isBootstrap:false,payload:nextStore.encodeAll()});
 nextStore.destroy();
 for(let i=0;i<2000 && (published.at(-1)?.length??0)<2;i++)await new Promise(resolve=>setTimeout(resolve,0));
 assert.deepEqual(published.at(-1),[{machineId:'m1',sessionId:'s1',text:'Run tests and check lint'},{machineId:'m1',sessionId:'s2',text:'Commit the changes'}]);
 stop();
 for(let i=0;i<2000 && !natives[0].closed;i++)await new Promise(resolve=>setTimeout(resolve,0));
 assert.equal(natives[0].closed,true);
 assert.deepEqual(published.at(-1),[]);
});

test('only admitted Streams traffic gets mobile diagnostics',async(t)=>{
 t.mock.timers.enable({apis:['Date'],now:1000});
 const requests=[];
 const access=createReadAccess(async request=>{requests.push(request);return new Response('{}')},undefined,{timeUrl:'https://worker.example.org/api/time'});
 access.configure(config);
 await access.fetch('https://worker.example.org/api/time');
 await access.fetch('https://streams.example.org/ds/lody/workspace%3Ameta/bootstrap',{headers:{authorization:'Bearer secret'}});
 assert.equal(requests[0].headers.has('X-Loro-Client'),false);
 const stream=requests[1];
 assert.equal(stream.headers.get('authorization'),'Bearer secret');
 assert.equal(stream.redirect,'error');
 assert.match(stream.headers.get('X-Loro-Client'),/runtime=mobile;platform=android;sdk=js;sdk_version=0.17.1;crdt_version=0.26.2$/);
 const context=stream.headers.get('X-Loro-Context');
 assert.match(context,/^entry=shared;action=sync;phase=bootstrap;instance=[a-f0-9]{16}$/);
 assert.match(stream.headers.get('X-Loro-Client'),/^[ -~]{1,512}$/);
 await access.fetch(stream.url);
 assert.equal(requests[2].headers.get('X-Loro-Context'),context);
 t.mock.timers.tick(900_000);
 await access.fetch(stream.url);
 assert.match(requests[3].headers.get('X-Loro-Context'),/;instance=[a-f0-9]{16}$/);
 assert.notEqual(requests[3].headers.get('X-Loro-Context'),context);
});

test('pilot routes only authorized requests and preserves the append body',async()=>{
 const sent=[];
 const routes={
  reset(){},configure(){},setForeground(){},
  fetch(send,url){return send('https://tokyo-streams.lody.ai'+url.pathname);}
 };
 const access=createReadAccess(async request=>{
  sent.push([request.url,request.credentials,request.redirect,await request.text()]);
  return new Response(null,{status:204});
 },undefined,{routes});
 access.configure(config);
 const append=id=>access.fetch(config.gatewayBaseUrl+'/ds/lody/'+id+':meta',{method:'POST',body:'bytes'});
 await assert.rejects(append('other'),/network_denied/);
 await append('workspace');
 assert.deepEqual(sent,[['https://tokyo-streams.lody.ai/ds/lody/workspace:meta','omit','error','bytes']]);
});

test('each grant decides whether reads use the Tokyo relay',async(t)=>{
 const {StreamsRoutes,managedGatewayFor}=await import('../vendor/cloud-runtime/src/runtime/streams-routes.ts');
 t.mock.method(Date,'now',()=>Date.UTC(2027,0,1));
 const tokyo='https://tokyo-streams.lody.ai';
 const gatewayBaseUrl=managedGatewayFor('https://write-a.streams-api-x.loro.dev');
 const routes=new StreamsRoutes(async base=>base===tokyo?40:400);
 const sent=[];
 const access=createReadAccess(async request=>{sent.push(request.url);return new Response('ok');},undefined,{routes,managedGatewayFor});
 access.configure({workspaceId:'workspace',gatewayBaseUrl});
 const read=()=>access.fetch(gatewayBaseUrl+'/ds/lody/workspace:meta');
 const grant=routeCandidates=>({token:'jwt',gatewayBaseUrl,expiresIn:600,...(routeCandidates?{routeCandidates}:{})});
 try {
  await read();
  access.grant(grant(['tokyo']));
  await routes.refresh();
  await read();
  access.grant(grant(undefined));
  await read();
  assert.deepEqual(sent,[gatewayBaseUrl,tokyo,gatewayBaseUrl].map(origin=>origin+'/ds/lody/workspace:meta'));
 } finally { routes.reset(); }
});

test('a grant delivered before connect still decides the route once the scope is configured',async(t)=>{
 const {StreamsRoutes,managedGatewayFor}=await import('../vendor/cloud-runtime/src/runtime/streams-routes.ts');
 t.mock.method(Date,'now',()=>Date.UTC(2027,0,1));
 const tokyo='https://tokyo-streams.lody.ai';
 const gatewayBaseUrl=managedGatewayFor('https://write-a.streams-api-x.loro.dev');
 const routes=new StreamsRoutes(async base=>base===tokyo?40:400);
 const sent=[];
 const access=createReadAccess(async request=>{sent.push(request.url);return new Response('ok');},undefined,{routes,managedGatewayFor});
 try {
  // Cold start: native refresh() hands the cached grant over before connect().
  access.grant({token:'jwt',gatewayBaseUrl,expiresIn:600,routeCandidates:['tokyo']});
  access.configure({workspaceId:'workspace',gatewayBaseUrl});
  await routes.refresh();
  await access.fetch(gatewayBaseUrl+'/ds/lody/workspace:meta');
  assert.deepEqual(sent,[tokyo+'/ds/lody/workspace:meta']);
 } finally { routes.reset(); }
});

test('a grant offering gcp lets reads move to the faster GCP endpoint',async(t)=>{
 const {StreamsRoutes,managedGatewayFor}=await import('../vendor/cloud-runtime/src/runtime/streams-routes.ts');
 t.mock.method(Date,'now',()=>Date.UTC(2027,0,1));
 const gcp='https://streams-api.loro.dev';
 const gatewayBaseUrl=managedGatewayFor('https://write-a.streams-api-x.loro.dev');
 const routes=new StreamsRoutes(async base=>base===gcp?30:400);
 const sent=[];
 const access=createReadAccess(async request=>{sent.push(request.url);return new Response('ok');},undefined,{routes,managedGatewayFor});
 const read=()=>access.fetch(gatewayBaseUrl+'/ds/lody/workspace:meta');
 try {
  access.configure({workspaceId:'workspace',gatewayBaseUrl});
  access.grant({token:'jwt',gatewayBaseUrl,expiresIn:3600,routeCandidates:['gcp']});
  await routes.refresh();
  await read();
  assert.deepEqual(sent,[gcp+'/ds/lody/workspace:meta']);
 } finally { routes.reset(); }
});

test('read-access bridge preserves healthy proxied sockets across late grant renewal and supports partial revocation, Retry-After, and setActive',async(t)=>{
 const {StreamsRoutes,managedGatewayFor}=await import('../vendor/cloud-runtime/src/runtime/streams-routes.ts');
 const prevWs=globalThis.WebSocket;
 const sockets=[];
 class MockRawSocket {
  constructor(url,protocols){
   this.url=url;this.protocols=protocols;this.protocol='loro-ds-v1.1';this.readyState=0;this.sent=[];this.closed=undefined;this._listeners=new Map();
   sockets.push(this);
  }
  addEventListener(type,fn){const s=this._listeners.get(type)??new Set();s.add(fn);this._listeners.set(type,s);}
  removeEventListener(type,fn){this._listeners.get(type)?.delete(fn);}
  _emit(type,event={}){this['on'+type]?.(event);for(const fn of [...(this._listeners.get(type)??[])])fn(event);}
  open(){this.readyState=1;this._emit('open',{});}
  send(data){this.sent.push(data);}
  close(code,reason){this.closed={code,reason};if(this.readyState!==3){this.readyState=3;this._emit('close',{code:code??1000,reason:reason??''});}}
 }
 globalThis.WebSocket=MockRawSocket;
 t.after(()=>{globalThis.WebSocket=prevWs;});

 let now=Date.UTC(2027,0,1);
 t.mock.method(Date,'now',()=>now);
 t.mock.method(Math,'random',()=>0);

 const tokyo='https://tokyo-streams.lody.ai';
 const gcp='https://streams-api.loro.dev';
 const gatewayBaseUrl=managedGatewayFor('https://write-a.streams-api-x.loro.dev');
 const gatewayWs=gatewayBaseUrl.replace('https:','wss:')+'/ds/ws';
 let probeCount=0;
 const routes=new StreamsRoutes(async base=>{
  probeCount++;
  return base===tokyo?25:base===gcp?70:250;
 });
 const events=[], fetched=[];
 let nextFetchResponse=()=>new Response('ok',{status:200});
 const access=createReadAccess(
  async request=>{fetched.push(request.url);return nextFetchResponse(request);},
  event=>events.push(event),
  {NativeWebSocket:MockRawSocket,routes,managedGatewayFor},
 );
 t.after(()=>routes.reset());

 access.configure({workspaceId:'workspace',gatewayBaseUrl});
 access.grant({token:'jwt-1',gatewayBaseUrl,expiresIn:60,routeCandidates:['tokyo','gcp']});
 await routes.refresh();

 // Open a proxied GuardedWebSocket and verify open/observer/security boundary passthrough.
 const ws=new access.WebSocket(gatewayWs,['loro-ds-v1.1']);
 let sawOpen=false, sawCloseCode;
 ws.onopen=()=>{sawOpen=true;};
 ws.onclose=ev=>{sawCloseCode=ev.code;};
 assert.equal(sockets[0].url,'wss://tokyo-streams.lody.ai/ds/ws');
 sockets[0].open();
 assert.equal(sawOpen,true);
 assert.equal(typeof ws.lodyWriteObserver(),'function');
 // Security boundary remains intact on proxied GuardedWebSocket.
 assert.throws(()=>ws.send('not-binary'),/network_denied/);
 // Re-open a clean proxied socket for late-renewal testing (the invalid frame closed sockets[0]).
 const wsLive=new access.WebSocket(gatewayWs,['loro-ds-v1.1']);
 sockets[1].open();

 // Late renewal after expiry (+70s) preserves the open Tokyo socket.
 now+=70_000;
 access.grant({token:'jwt-2',gatewayBaseUrl,expiresIn:3600,routeCandidates:['tokyo','gcp']});
 assert.equal(sockets[1].closed,undefined,'late renewal through access.grant must not kill healthy proxied socket');

 // Partial revocation removing `gcp` keeps the Tokyo socket alive.
 access.grant({token:'jwt-3',gatewayBaseUrl,expiresIn:3600,routeCandidates:['tokyo']});
 assert.equal(sockets[1].closed,undefined,'revoking only gcp must keep tokyo socket alive');

 // Full revocation (`grant(null)`) closes the remaining proxied socket.
 access.grant(null);
 assert.deepEqual(sockets[1].closed,{code:1000,reason:undefined});

 // Re-grant 3-route and verify 429 Retry-After flows through guardedFetch without auth failure and cools down Tokyo.
 access.grant({token:'jwt-4',gatewayBaseUrl,expiresIn:3600,routeCandidates:['tokyo','gcp']});
 await routes.refresh();
 fetched.length=0;
 nextFetchResponse=()=>new Response('slow down',{status:429,headers:{'Retry-After':'120'}});
 const limited=await access.fetch(gatewayBaseUrl+'/ds/lody/workspace%3Ameta');
 assert.equal(limited.status,429);
 assert.equal(limited.headers.get('Retry-After'),'120');
 assert.deepEqual(events,[],'429 must not trigger authorization_required or unavailable');
 assert.deepEqual(fetched,[tokyo+'/ds/lody/workspace%3Ameta']);

 fetched.length=0;
 nextFetchResponse=()=>new Response('ok',{status:200});
 await access.fetch(gatewayBaseUrl+'/ds/lody/workspace%3Ameta');
 assert.deepEqual(fetched,[gcp+'/ds/lody/workspace%3Ameta'],'cooled-down Tokyo route falls back to GCP');

 // setActive forwards to routes.setForeground and honors 5-min resume cooldown after a fresh race.
 await routes.pathChanged();
 const afterRaceProbes=probeCount;
 access.setActive(false);
 now+=2*60_000;
 access.setActive(true);
 assert.equal(probeCount,afterRaceProbes,'setActive(true) within 5m resume cooldown skips immediate re-probe');
 assert.equal(sawCloseCode,4000);
});
