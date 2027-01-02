import manifest from '../package.json' with {type:'json'};
import {decodeClientFrame,parseStreamErrorCode} from '@loro-dev/streams-client';

// Memory only. A page restart or clock rollback starts a new window.
let instance = '';
let started = 0;
function instanceField() {
  const now = Date.now();
  if (instance && now >= started && now - started < 900_000) return instance;
  try {
    const bytes = crypto.getRandomValues(new Uint8Array(8));
    instance = ';instance=' + Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');
    started = now;
    return instance;
  } catch {
    return '';
  }
}

const SHARD_SUFFIX_PATTERN = /^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$/i;
const CONTROL_SHARDS = ['a', 'b', 'c'];
const WRITE_SHARDS = ['a', 'b', 'c', 'd'];
const API_SHARDS = ['a', 'b'];
const READ_ONLY_EPHEMERAL_CHANNELS = new Set([
 'presence',
 'prompt-suggestions',
]);
const WRITE_BLOCKED_ERROR_CODES = new Set([
 'space_read_only',
 'space_quota_exceeded',
 'space_stream_limit_exceeded',
]);

function shardOriginsFor(suffix) {
 if(typeof suffix!=='string')return [];
 const normalized=suffix.trim().toLowerCase();
 if(!normalized || normalized.endsWith('.local') || normalized.endsWith('.internal') || !SHARD_SUFFIX_PATTERN.test(normalized))return [];
 return [
  ...CONTROL_SHARDS.map(id=>`https://control-${id}.${normalized}`),
  ...WRITE_SHARDS.map(id=>`https://write-${id}.${normalized}`),
  ...API_SHARDS.map(id=>`https://api-${id}.${normalized}`),
  `https://presence.${normalized}`,
 ];
}

/**
 * Network permission comes only from the native-validated workspace grant, plus one exact
 * credential-free read: the server time ([timeUrl], `GET <worker>/api/time`) the Status view
 * clock calibrates against. With [NativeWebSocket], the grant origin's `loro-ds-v1` socket
 * carries exactly the reads and appends HTTP may make, plus read-only workspace presence and
 * prompt-suggestions channels.
 */
export function createReadAccess(fetch, emit=()=>{}, {timeUrl,NativeWebSocket,routes,managedGatewayFor}={}) {
 let config, active=true, routeScope, latestGrant;
 const time=timeUrl ? new URL(timeUrl) : undefined;
 if(time && (time.protocol!=='https:' || time.username || time.password || time.search || time.hash || time.port || time.pathname!=='/api/time')) throw Error('network_denied');
 const requests=new Set(), waiters=new Set(), sockets=new Set();
 function configure(value) {
  const gateway=new URL(value.gatewayBaseUrl);
  if(gateway.protocol!=='https:' || gateway.username || gateway.password || gateway.search || gateway.hash || gateway.port) throw Error('network_denied');
  if(!/^[a-zA-Z0-9_-]{1,128}$/.test(value.workspaceId)) throw Error('network_denied');
  const streamPath=gateway.pathname.replace(/\/$/, '')+'/ds/';
  const allowedOrigins=new Set([gateway.origin,...shardOriginsFor(value.shardHostSuffix)]);
  config={origin:gateway.origin,allowedOrigins,prefix:streamPath+'lody/',workspace:value.workspaceId};
  routeScope=undefined;
  if(routes && managedGatewayFor) {
   routes.reset();
   if(gateway.pathname==='/' && managedGatewayFor(gateway.origin)===gateway.origin)
    routeScope={gateway:gateway.href,shards:value.shardHostSuffix==='streams-api-x.loro.dev' ? allowedOrigins : new Set()};
   // On a cold start the grant can arrive before connect configures the scope.
   if(routeScope && latestGrant) applyGrant(latestGrant);
  }
  // A socket authenticated for the previous scope never serves the next one.
  for(const socket of [...sockets]) socket.close(4000,'scope_changed');
 }
 function applyGrant(value) {
  routes.configure(routeScope.gateway,value.routeCandidates,value.expires,routeScope.shards,null);
 }
 // As on iOS, each grant decides offered routes (`tokyo` / `gcp`); renewing the same offer updates
 // expiry in place without killing healthy proxied sockets, and withdrawing closes only revoked routes.
 // The latest grant is kept (with its original expiry) so a later configure still applies it.
 function grant(value) {
  if(!routes) return;
  latestGrant=value ? {routeCandidates:value.routeCandidates,expires:Date.now()+value.expiresIn*1000} : undefined;
  if(!routeScope) return;
  if(!latestGrant) return routes.reset();
  applyGrant(latestGrant);
 }
 function allowed(request) {
  const url=new URL(request.url);
  // The credential-free `loro-ds-v1` capability probe (426 when WebSocket is served).
  if(NativeWebSocket && config && request.method==='GET' && url.origin===config.origin && url.pathname==='/ds/ws' && !url.search && !url.hash && !url.username && !url.password && !request.headers.has('Authorization'))return true;
  if(!config || !['GET','HEAD','POST','PUT'].includes(request.method) || url.username || url.password || url.hash) return false;
  if(!config.allowedOrigins.has(url.origin) || !url.pathname.startsWith(config.prefix)) return false;
  const parts=url.pathname.slice(config.prefix.length).split('/');
  if(parts.length>2 || (parts.length===2 && parts[1]!=='bootstrap')) return false;
  let stream;try{stream=decodeURIComponent(parts[0])}catch{return false}
  const read=['GET','HEAD'].includes(request.method);
  if(parts.length===2 && !read)return false;
  if(url.searchParams.has('ephemeral') && !read)return false;
  if(stream===config.workspace+':meta')return read || request.method==='POST';
  if(new RegExp('^'+config.workspace+':mf:[a-zA-Z0-9_-]{1,128}$').test(stream))return read || request.method==='POST';
  // Schedules: the Flock registry and one schedule's Loro doc are each created, read and appended.
  // Agent Roles: the workspace Flock is read, created when missing and appended by Role edits.
  if(stream===config.workspace+':wf:workspace')return read || ['PUT','POST'].includes(request.method);
  // Bot custom avatars: lazy read-only Flock (`{workspace}:ba`).
  if(stream===config.workspace+':ba')return read;
  // Prompt shortcuts: workspace-scoped index Flock and body docs.
  if(stream===config.workspace+':shortcut-index')return read || ['PUT','POST'].includes(request.method);
  if(new RegExp('^'+config.workspace+':shortcut:[^:/]{1,600}$').test(stream))return read || ['PUT','POST'].includes(request.method);
  if(stream===config.workspace+':sr')return true;
  if(new RegExp('^'+config.workspace+':schedule:[a-zA-Z0-9_-]{1,128}$').test(stream))return true;
  if(new RegExp('^'+config.workspace+':td:[^:/]{1,512}:\\d{4}-\\d{2}-\\d{2}$').test(stream))return true;
  if(new RegExp('^'+config.workspace+':s:[a-zA-Z0-9_-]{1,128}$').test(stream))return true;
  // Roost 0.5.0 bidirectional session history stream (`{workspaceId}:sh:{sessionId}`, no /bootstrap).
  if(new RegExp('^'+config.workspace+':sh:[a-zA-Z0-9_-]{1,128}$').test(stream))return parts.length===1;
  if(new RegExp('^'+config.workspace+':rpc:req:[a-zA-Z0-9_-]{1,128}$').test(stream))return request.method==='POST';
  return new RegExp('^'+config.workspace+':rpc:res:[a-zA-Z0-9_-]{1,128}:[a-zA-Z0-9_-]{1,128}$').test(stream) && (read || request.method==='PUT');
 }
 function setActive(value) {
  active=value;
  routes?.setForeground(value);
  // Distinguish host suspension from a transport AbortError after SDK wrapping.
  if(!active) for(const controller of requests) controller.abort(new DOMException('runtime_suspended','AbortError'));
  if(!active) for(const socket of [...sockets]) socket.close(4000,'runtime_suspended');
  else {for(const wake of [...waiters]) wake();}
 }
 async function guardedFetch(input, init) {
  const original=new Request(input,init);
  if(time && original.method==='GET' && original.url===time.href) return timeRead(original);
  if(!allowed(original)) throw Error('network_denied');
  if(!active && !['GET','HEAD'].includes(original.method))throw Error('inactive_write');
  if(!active) await new Promise((resolve,reject)=>{
   const cleanup=()=>{waiters.delete(wake);original.signal.removeEventListener('abort',abort)};
   const wake=()=>{cleanup();resolve()};const abort=()=>{cleanup();reject(Error('cancelled'))};
   if(original.signal.aborted)return abort();
   if(waiters.size>=32)return reject(Error('network_busy'));
   waiters.add(wake);original.signal.addEventListener('abort',abort,{once:true});
  });
  original.signal.throwIfAborted();
  if(requests.size>=32)throw Error('network_busy');
  const controller=new AbortController();requests.add(controller);
  // The caller's signal is forwarded by hand and unhooked when the request ends, instead of
  // AbortSignal.any: a fallback any (WebView before 116) keeps its listener on the input for that
  // signal's whole life, so a long-lived caller signal would collect one per request.
  const forward=()=>controller.abort(original.signal.reason);
  original.signal.addEventListener('abort',forward,{once:true});
  const release=()=>{requests.delete(controller);original.signal.removeEventListener('abort',forward);};
  const request=new Request(original,{redirect:'error',credentials:'omit',signal:controller.signal});
  const url=new URL(request.url);
  // Keep the credential-free probe a simple GET. The native gate denies OPTIONS on /ds/ws.
  if(url.pathname!=='/ds/ws') {
   const version=typeof LODY_MOBILE_VERSION==='string'?LODY_MOBILE_VERSION:'';
   const appRelease=version.length<=32 && /^\d{1,10}\.\d{1,10}\.\d{1,10}(?:-(?:alpha|beta|rc|nightly|dev|canary)(?:\.\d{1,10})*)?$/u.test(version)?';app_version='+version:'';
   const phase=url.pathname.endsWith('/bootstrap')?'bootstrap':url.searchParams.has('live')?'live':url.searchParams.has('offset')?'catchup':'initial';
   const client='v=1;app=lody'+appRelease+';runtime=mobile;platform=android;sdk=js;sdk_version='+manifest.dependencies['@loro-dev/streams-client']+';crdt_version='+manifest.dependencies['@loro-dev/streams-crdt'];
   if(/^[A-Za-z0-9=;_.+-]{1,512}$/u.test(client)) request.headers.set('X-Loro-Client',client);
   request.headers.set('X-Loro-Context','entry=shared;action=sync;phase='+phase+instanceField());
  }
  try {
   // Retain the authorized request for direct reads. Only materialize a body when
   // forwarding a write (Chromium does not support streaming uploads on every path).
   const response=routes ? await routes.fetch(async target=>{
    if(String(target)===request.url)return fetch(request);
    const body=request.body===null ? undefined : await request.arrayBuffer();
    return fetch(new Request(target,{method:request.method,headers:request.headers,body,
     credentials:'omit',redirect:'error',signal:request.signal}));
   },url,request.url,{method:request.method,signal:request.signal}) : await fetch(request);
   // A write-blocked 403 (`space_read_only`, etc.) rejects mutations while keeping workspace reads live.
   const errorCode=response.status===403 ? parseStreamErrorCode(response.headers.get('stream-error-code')) : undefined;
   if(response.status===401 || (response.status===403 && !WRITE_BLOCKED_ERROR_CODES.has(errorCode??'')))emit({type:'networkStatus',status:'authorization_required'});
   // WebView may expose an empty stream for a null-body HTTP status.
   // Re-wrapping it with a ReadableStream makes Response throw a TypeError.
   if([204,205,304].includes(response.status)) {
    release();
    await response.body?.cancel();
    return new Response(null,{status:response.status,statusText:response.statusText,headers:response.headers});
   }
   if(!response.body){release();return response;}
   const reader=response.body.getReader();let bytes=0;
   const body=new ReadableStream({
    async pull(output){try {
     const part=await reader.read();
     if(part.done){release();output.close();return;}
     bytes+=part.value.byteLength;if(bytes>16*1024*1024)throw Error('response_too_large');
     output.enqueue(part.value);
    }catch(error){release();controller.abort();void reader.cancel().catch(()=>{});output.error(error);}},
    cancel(){release();controller.abort();return reader.cancel();}
   });
   return new Response(body,{status:response.status,statusText:response.statusText,headers:response.headers});
  } catch(error) {
   release();
   // Closing a session or suspending the app cancels its request, not the network.
   if(!request.signal.aborted)emit({type:'networkStatus',status:'unavailable'});
   throw error;
  }
 }
 // The server time read: no credentials, cookies or redirects, a bounded JSON body, never while suspended.
 async function timeRead(original) {
  if(!active)throw Error('inactive_read');
  const response=await fetch(new Request(original,{redirect:'error',credentials:'omit'}));
  const text=await response.text();
  if(text.length>4096)throw Error('response_too_large');
  return new Response(text,{status:response.status,statusText:response.statusText,headers:response.headers});
 }
 // A frame names `{bucket}/{stream}`; it is permitted exactly when the equivalent HTTP request is.
 function permits(stream, method) {
  if(typeof stream!=='string' || !stream.startsWith('lody/'))return false;
  const name=stream.slice('lody/'.length);
  if(!name || name.includes('/'))return false;
  return allowed(new Request(config.origin+config.prefix+encodeURIComponent(name),{method}));
 }
 // JOIN = GET, APPEND = POST, `createIfNotFound` = PUT. Ephemeral channels (`presence` and
 // `prompt-suggestions`) are read-only JOINs of this workspace's `:meta` stream; this runtime
 // never publishes ephemeral updates.
 function permitted(frame, aliases) {
  if(['ping','pong','auth'].includes(frame.type))return true;
  if(frame.type==='leave'){aliases.delete(frame.alias);return true;}
  const creates=frame.createIfNotFound===true;
  if(frame.type==='join'){
   if(!permits(frame.stream,'GET') || (creates && !permits(frame.stream,'PUT')))return false;
   aliases.set(frame.alias,frame.stream);
   return true;
  }
  if(frame.type==='append'){
   const stream=frame.stream ?? aliases.get(frame.alias);
   return permits(stream,'POST') && (!creates || permits(stream,'PUT'));
  }
  if(frame.type==='eph_join'){
   const stream=frame.stream ?? aliases.get(frame.baseAlias);
   if(!READ_ONLY_EPHEMERAL_CHANNELS.has(frame.channel) || stream!==`lody/${config.workspace}:meta` || !permits(stream,'GET'))return false;
   aliases.set(frame.alias,stream);
   return true;
  }
  return false;
 }
 // Background cannot open sockets; each connection is bound to the grant origin's `/ds/ws`.
 class GuardedWebSocket {
  static CONNECTING=0;static OPEN=1;static CLOSING=2;static CLOSED=3;
  #socket;
  #aliases=new Map();
  onopen=null;onmessage=null;onclose=null;onerror=null;
  constructor(url, protocols) {
   if(!active)throw Error('inactive_socket');
   if(!config)throw Error('network_denied');
   const target=new URL(url);
   if(target.protocol!=='wss:' || target.host!==new URL(config.origin).host || target.pathname!=='/ds/ws' || target.search || target.hash || target.username || target.password)throw Error('network_denied');
   if(sockets.size>=4)throw Error('network_busy');
   const socket=routes ? routes.webSocketFactory(target.href,{protocols:typeof protocols==='string'?[protocols]:protocols??[]})
    : new NativeWebSocket(target.href,protocols);
   this.#socket=socket;sockets.add(this);
   socket.onopen=event=>this.onopen?.(event);
   socket.onmessage=event=>this.onmessage?.(event);
   socket.onerror=event=>this.onerror?.(event);
   socket.onclose=event=>{sockets.delete(this);this.onclose?.(event);};
  }
  lodyWriteObserver(){return this.#socket.lodyWriteObserver?.();}
  lodySyncSample(signal){this.#socket.lodySyncSample?.(signal);}
  get protocol(){return this.#socket.protocol;}
  get readyState(){return this.#socket.readyState;}
  get binaryType(){return this.#socket.binaryType;}
  set binaryType(value){this.#socket.binaryType=value;}
  send(data) {
   let frame;
   try {
    if(!(data instanceof Uint8Array || data instanceof ArrayBuffer))throw Error('text_frame');
    frame=decodeClientFrame(data instanceof Uint8Array?data:new Uint8Array(data),this.protocol==='loro-ds-v1.1');
   } catch {frame=undefined;}
   if(!frame || !permitted(frame,this.#aliases)) {
    this.close(4000,'network_denied');
    throw Error('network_denied');
   }
   this.#socket.send(data);
  }
  close(code,reason){
   if(code===undefined)this.#socket.close();
   else if(reason===undefined)this.#socket.close(code);
   else this.#socket.close(code,reason);
  }
 }
 return {configure,grant,setActive,fetch:guardedFetch,...(NativeWebSocket?{WebSocket:GuardedWebSocket}:{})};
}
