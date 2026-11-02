// Genuine backpressure: pause the TCP reader, not just the message callback.
import { createRequire } from 'node:module';
let WebSocket;
try { WebSocket = createRequire(import.meta.url)('ws'); }
catch { WebSocket = createRequire(new URL('../frontend/package.json', import.meta.url))('ws'); }
const tokens=(process.env.ACCESS_TOKENS || '').split(',').filter(Boolean);
if (!tokens.length) throw new Error('ACCESS_TOKENS required');
const base=process.env.BASE_URL || 'http://localhost:8089';
const count=Number(process.env.SLOW_CONNECTIONS || 10);
const sockets=new Set(); let finished=false;
async function connect(index) {
  if (finished) return;
  try {
    const result=await fetch(base+'/api/v1/auth/ws-ticket',{method:'POST',headers:{Authorization:`Bearer ${tokens[index%tokens.length]}`,'Content-Type':'application/json'},body:'{}',signal:AbortSignal.timeout(5000)});
    if (!result.ok) throw new Error(`ticket HTTP ${result.status}`);
    const {data}=await result.json();
    if (finished) return;
    const socket=new WebSocket(`${base.replace(/^http/,'ws')}/ws/chat?roomId=${process.env.ROOM_ID || 1}&ticket=${encodeURIComponent(data.ticket)}`);
    sockets.add(socket); let heartbeat;
    socket.on('open',()=>{
      socket._socket.pause();
      heartbeat=setInterval(()=>{ if (socket.readyState===WebSocket.OPEN) socket.send(JSON.stringify({type:'HEARTBEAT'})); },20000);
    });
    socket.on('error',()=>socket.terminate());
    socket.on('close',()=>{clearInterval(heartbeat);sockets.delete(socket);if(!finished)setTimeout(()=>connect(index),1000+Math.random()*4000);});
  } catch (error) { console.error(error.message); if(!finished)setTimeout(()=>connect(index),2000+Math.random()*4000); }
}
for(let i=0;i<count;i++)setTimeout(()=>connect(i),i*1000);
setTimeout(()=>{finished=true;for(const socket of sockets)socket.terminate();},Number(process.env.STAGE_SECONDS || process.env.HOLD_SECONDS || 1800)*1000);
