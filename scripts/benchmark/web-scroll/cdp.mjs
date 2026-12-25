// Minimal Chrome DevTools Protocol client over the built-in WebSocket/HTTP globals
// (Node 22+). Zero npm dependencies: launch a headless shell, attach to one page target,
// and send flattened-session commands.
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import net from 'node:net';

export function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/** Reserve a loopback port by binding :0 and reading it back, then closing the socket. */
export function getFreePort() {
  return new Promise((resolve, reject) => {
    const server = net.createServer();
    server.unref();
    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      server.close((err) => (err ? reject(err) : resolve(port)));
    });
  });
}

export async function fetchJson(url, timeoutMs = 5000) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const response = await fetch(url, { signal: controller.signal });
    if (!response.ok) throw new Error(`HTTP ${response.status} for ${url}`);
    return await response.json();
  } finally {
    clearTimeout(timer);
  }
}

/**
 * Launch the headless Chrome binary with fixed flags for repeatable canvas rendering,
 * software WebGL (Skiko needs a WebGL context) and full-rate rAF timers. Returns the
 * browser handle, its DevTools endpoint, and a disposer that kills the whole process group.
 */
export async function launchChrome({
  chromeBin,
  profileDir,
  logPath,
  pidFile,
  viewportWidth,
  viewportHeight,
}) {
  const port = await getFreePort();
  let logFd = fs.openSync(logPath, 'a');
  const args = [
    `--remote-debugging-port=${port}`,
    `--user-data-dir=${profileDir}`,
    `--window-size=${viewportWidth},${viewportHeight}`,
    '--no-first-run',
    '--no-default-browser-check',
    '--hide-scrollbars',
    '--mute-audio',
    '--autoplay-policy=no-user-gesture-required',
    '--disable-background-timer-throttling',
    '--disable-renderer-backgrounding',
    '--disable-backgrounding-occluded-windows',
    '--force-device-scale-factor=1',
    // Skiko's Compose canvas needs WebGL. The headless shell has no GPU; SwiftShader
    // software GL with the explicit Chrome 137+ opt-in renders the real app.
    '--use-angle=swiftshader',
    '--enable-unsafe-swiftshader',
    '--ignore-gpu-blocklist',
    '--enable-webgl',
    'about:blank',
  ];
  const child = spawn(chromeBin, args, {
    stdio: ['ignore', 'pipe', 'pipe'],
    detached: true,
  });
  let tail = '';
  const capture = (chunk) => {
    const text = chunk.toString();
    tail = (tail + text).slice(-4000);
    if (logFd != null) {
      try {
        fs.writeSync(logFd, text);
      } catch {
        // Log write failures must not kill the benchmark.
      }
    }
  };
  child.stdout.on('data', capture);
  child.stderr.on('data', capture);
  child.on('error', (err) => {
    tail += `\nspawn error: ${err.message}`;
  });
  if (pidFile) {
    try {
      fs.writeFileSync(pidFile, `${child.pid}\n`);
    } catch {
      // Best-effort backstop for the shell trap.
    }
  }

  const deadline = Date.now() + 20000;
  let version = null;
  let lastError = null;
  while (Date.now() < deadline) {
    if (child.exitCode !== null) {
      throw new Error(`Chrome exited early (code ${child.exitCode}):\n${tail}`);
    }
    try {
      version = await fetchJson(`http://127.0.0.1:${port}/json/version`, 1000);
      break;
    } catch (err) {
      lastError = err;
      await sleep(100);
    }
  }
  try {
    fs.closeSync(logFd);
  } catch {
    // ignore
  }
  logFd = null;
  if (!version) {
    await stopChrome({ child });
    throw new Error(`Chrome DevTools endpoint did not come up: ${lastError?.message ?? 'timeout'}\n${tail}`);
  }
  return {
    child,
    port,
    version,
    tail: () => tail,
    async stop() {
      await stopChrome({ child });
    },
  };
}

export async function stopChrome({ child }) {
  if (!child || child.exitCode !== null) return;
  const exited = new Promise((resolve) => child.once('exit', resolve));
  const signalGroup = (signal) => {
    try {
      process.kill(-child.pid, signal);
    } catch {
      try {
        child.kill(signal);
      } catch {
        // already gone
      }
    }
  };
  signalGroup('SIGTERM');
  const timedOut = await Promise.race([exited.then(() => false), sleep(4000).then(() => true)]);
  if (timedOut) {
    signalGroup('SIGKILL');
    await Promise.race([exited, sleep(2000)]);
  }
}

export class CdpConnection {
  constructor(wsUrl) {
    this.wsUrl = wsUrl;
    this.ws = null;
    this.nextId = 1;
    this.pending = new Map();
    this.listeners = [];
    this.closed = false;
  }

  async connect() {
    await new Promise((resolve, reject) => {
      const ws = new WebSocket(this.wsUrl);
      this.ws = ws;
      ws.addEventListener('open', () => resolve(), { once: true });
      ws.addEventListener('error', (event) => reject(new Error(`WebSocket error: ${event?.message ?? 'connect failed'}`)), {
        once: true,
      });
      ws.addEventListener('message', (event) => this.handleMessage(event.data));
      ws.addEventListener('close', () => {
        this.closed = true;
        for (const { reject } of this.pending.values()) {
          reject(new Error('CDP connection closed'));
        }
        this.pending.clear();
      });
    });
  }

  handleMessage(data) {
    let message;
    try {
      message = JSON.parse(typeof data === 'string' ? data : Buffer.from(data).toString('utf8'));
    } catch {
      return;
    }
    if (message.id != null) {
      const pending = this.pending.get(message.id);
      if (!pending) return;
      this.pending.delete(message.id);
      if (message.error) {
        pending.reject(new Error(`${pending.method}: ${JSON.stringify(message.error)}`));
      } else {
        pending.resolve(message.result ?? {});
      }
      return;
    }
    if (message.method) {
      for (const listener of this.listeners) {
        try {
          listener(message);
        } catch (err) {
          // A listener bug must not break CDP message routing.
          console.error(`event listener error: ${err.stack ?? err}`);
        }
      }
    }
  }

  onEvent(listener) {
    this.listeners.push(listener);
  }

  send(method, params = {}, sessionId = undefined) {
    if (this.closed) return Promise.reject(new Error(`CDP closed before ${method}`));
    const id = this.nextId++;
    const payload = { id, method, params };
    if (sessionId) payload.sessionId = sessionId;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject, method });
      try {
        this.ws.send(JSON.stringify(payload));
      } catch (err) {
        this.pending.delete(id);
        reject(err);
      }
    });
  }

  close() {
    try {
      this.ws?.close();
    } catch {
      // ignore
    }
  }
}

/** Create a page target, attach to it flattened, and return a session-bound command function. */
export async function openPage(cdp, { viewportWidth, viewportHeight }) {
  const { targetId } = await cdp.send('Target.createTarget', { url: 'about:blank' });
  const { sessionId } = await cdp.send('Target.attachToTarget', { targetId, flatten: true });
  const session = {
    targetId,
    sessionId,
    send: (method, params) => cdp.send(method, params, sessionId),
  };
  await session.send('Page.enable');
  await session.send('Runtime.enable');
  await session.send('Network.enable');
  await session.send('Log.enable');
  await session.send('Emulation.setDeviceMetricsOverride', {
    width: viewportWidth,
    height: viewportHeight,
    deviceScaleFactor: 1,
    mobile: false,
  });
  return session;
}
