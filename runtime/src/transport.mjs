export const MAX_MESSAGE_BYTES = 8 * 1024 * 1024;
export const CHUNK_CHARACTERS = 16384;
export const MAX_READ_FILE_REPLY_BYTES = MAX_MESSAGE_BYTES - 4096;
export function boundReadFileReply(result, fallbackPath, limit = MAX_READ_FILE_REPLY_BYTES) {
  if (result?.status !== 'ok') return result;
  if (new TextEncoder().encode(JSON.stringify(result)).byteLength > limit) {
    return {status:'error',path:result.path ?? fallbackPath,code:'too_large'};
  }
  return result;
}
export function createSender(post) {
  let sequence = 0;
  return message => {
    const text = JSON.stringify(message);
    if (new TextEncoder().encode(text).byteLength > MAX_MESSAGE_BYTES) {
      post(JSON.stringify({type:'bridgeError',code:'message_too_large'})); return;
    }
    if (text.length <= CHUNK_CHARACTERS) { post(text); return; }
    const id = String(++sequence), total = Math.ceil(text.length / CHUNK_CHARACTERS);
    for (let index = 0; index < total; index++) {
      post(JSON.stringify({type:'bridgeChunk',id,index,total,data:text.slice(index*CHUNK_CHARACTERS,(index+1)*CHUNK_CHARACTERS)}));
    }
  };
}
