/** Reads the environment. Errors name the setting and never repeat its value. */
export function readConfig(env) {
  const secret = (name, length) => {
    const value = env[name] ?? '';
    if (value.length < length) throw new Error(`${name} must have at least ${length} characters`);
    return value;
  };
  const number = (name, fallback, max) => {
    const value = Number(env[name] || fallback);
    if (!Number.isInteger(value) || value < 1 || value > max) throw new Error(`${name} must be a whole number from 1 to ${max}`);
    return value;
  };
  const syncToken = secret('SYNC_TOKEN', 32);
  const viewPassword = secret('VIEW_PASSWORD', 12);
  if (syncToken === viewPassword) throw new Error('VIEW_PASSWORD must differ from SYNC_TOKEN');
  return {
    syncToken,
    viewPassword,
    dataDir: env.DATA_DIR || './data',
    port: number('PORT', 8080, 65535),
    maxDeltaBytes: number('MAX_DELTA_MB', 64, 512) * 2 ** 20,
    maxBlobBytes: number('MAX_FILE_MB', 2048, 1_000_000) * 2 ** 20,
  };
}
