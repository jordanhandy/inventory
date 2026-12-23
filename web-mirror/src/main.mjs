import { readConfig } from './config.mjs';
import { createServer } from './server.mjs';
import { openStore } from './store.mjs';

let config;
try {
  config = readConfig(process.env);
} catch (error) {
  console.error(error.message);
  process.exit(1);
}
const store = openStore(config.dataDir);
const server = createServer({ store, ...config });
server.listen(config.port, () => console.log(`Catalogic mirror is listening on port ${config.port}`));
for (const signal of ['SIGINT', 'SIGTERM']) {
  process.once(signal, () => {
    server.close(() => { store.close(); process.exit(0); });
    server.closeIdleConnections();
    setTimeout(() => process.exit(0), 5_000).unref();
  });
}
