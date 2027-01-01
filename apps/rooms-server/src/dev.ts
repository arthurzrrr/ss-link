
import { startLocalServer } from './node-server';

void startLocalServer({
  port: Number(process.env.PORT ?? 8787),
  host: '0.0.0.0',
}).then((server) => {
  console.log(`Servidor de salas local en ${server.url} (Ctrl+C para pararlo)`);
  console.log('Android Emulator: ws://10.0.2.2:8787');
});
