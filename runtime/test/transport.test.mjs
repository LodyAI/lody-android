import test from 'node:test';
import assert from 'node:assert/strict';
import {boundReadFileReply,createSender} from '../src/transport.mjs';
test('large Unicode payloads cross the bridge in bounded ordered frames',()=>{
 const frames=[];const message={type:'reply',id:'a',value:'中文😀'.repeat(180000)};
 createSender(s=>frames.push(JSON.parse(s)))(message);
 assert.ok(frames.length>1);
 assert.ok(frames.every((f,i)=>f.type==='bridgeChunk' && f.index===i && f.data.length<=16384));
 assert.deepEqual(JSON.parse(frames.map(f=>f.data).join('')),message);
});
test('5 MiB binary readFile reply crosses the bridge without hitting the 8 MiB limit',()=>{
 const frames=[];
 const base64='A'.repeat(Math.ceil((5*1024*1024)/3)*4);
 const value=boundReadFileReply({status:'ok',path:'photo.png',kind:'binary',base64,mimeType:'image/png',bytes:5*1024*1024},'photo.png');
 assert.equal(value.status,'ok');
 createSender(s=>frames.push(JSON.parse(s)))({type:'reply',id:'r5m',value});
 assert.ok(frames.length>1 && frames.length<=512);
 assert.ok(frames.every(f=>f.type==='bridgeChunk'));
 assert.equal(JSON.parse(frames.map(f=>f.data).join('')).value.base64.length,base64.length);
});
test('heavily escaped text readFile reply over the bridge budget degrades to too_large instead of bridgeError',()=>{
 const hugeEscaped='"'.repeat(4.5*1024*1024);
 const bounded=boundReadFileReply({status:'ok',path:'dense.json',kind:'text',text:hugeEscaped,bytes:hugeEscaped.length},'dense.json');
 assert.deepEqual(bounded,{status:'error',path:'dense.json',code:'too_large'});
});
test('oversize payload is rejected before any partial transmission',()=>{
 const frames=[];createSender(s=>frames.push(JSON.parse(s)))({value:'中'.repeat(3*1024*1024)});
 assert.deepEqual(frames,[{type:'bridgeError',code:'message_too_large'}]);
});
