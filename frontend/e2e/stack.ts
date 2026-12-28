/** Starts everything the browser tests need, on ports of their own, and stops it again. */
import { exec, execSync, spawn, type ChildProcess } from 'node:child_process';
import { createWriteStream, mkdirSync, readFileSync, readdirSync } from 'node:fs';
import { connect, createServer } from 'node:net';
import { join } from 'node:path';
import { promisify } from 'node:util';

const HOST = '127.0.0.1';
/** What a developer runs, plus 200. The last three are also in compose.yaml. */
const PORTS = { app: 5373, api: 8285, database: 5634, smtp: 1226, mailpit: 8226 };
export const APP = `http://${HOST}:${PORTS.app}`;
export const API = `http://${HOST}:${PORTS.api}`;
export const MAILPIT = `http://${HOST}:${PORTS.mailpit}`;

const FRONTEND = join(import.meta.dirname, '..');
const BACKEND = join(FRONTEND, '..', 'backend');
const API_LOG = join(FRONTEND, 'test-results', 'api.log');

// Through the shell, because it finds programs that node doesn't: on Windows, node stops at a stray quote in the PATH.
const run = promisify(exec);
const DOCKER = { command: 'docker compose --project-name qirsh-e2e --file compose.yaml', cwd: import.meta.dirname };
export async function compose(command: string, input = ''): Promise<string> {
  const running = run(`${DOCKER.command} ${command}`, { cwd: DOCKER.cwd });
  running.child.stdin!.end(input);
  return (await running).stdout;
}

const answers = (port: number, host: string) => new Promise<boolean>((resolve) => {
  const socket = connect(port, host);
  socket.once('connect', () => { socket.destroy(); resolve(true); });
  socket.once('error', () => resolve(false));
});
const canListen = (port: number) => new Promise<boolean>((resolve) => {
  const server = createServer().once('error', () => resolve(false));
  server.listen(port, HOST, () => server.close(() => resolve(true)));
});
/** Asks both ways: Windows lets two programs listen on one port when only one of them named the address. */
const isFree = async (port: number) =>
  !(await answers(port, HOST)) && !(await answers(port, '::1')) && await canListen(port);

async function requireFreePorts() {
  const taken: string[] = [];
  for (const [what, port] of Object.entries(PORTS)) {
    if (!await isFree(port)) taken.push(`Port ${port} is taken. The browser tests need it (${what}).`);
  }
  if (taken.length) {
    throw new Error(`${taken.join('\n')}\nStop what uses it. If that is an earlier run that was cut off: `
      + 'docker compose -p qirsh-e2e down');
  }
}

/** Runs a build step. Its output shows only if it fails. */
async function build(what: string, command: string, cwd: string) {
  console.log(`Building the ${what}`);
  try {
    await run(command, { cwd, maxBuffer: 64 * 1024 * 1024 });
  } catch (error) {
    const { message, stdout } = error as { message: string; stdout: string };
    throw new Error(`The ${what} didn't build. ${message}\n${stdout}`);
  }
}

function packagedApi(): string {
  const target = join(BACKEND, 'target');
  const jars = readdirSync(target).filter((name) => name.endsWith('.jar'));
  if (jars.length !== 1) throw new Error(`Expected one jar in ${target}, found: ${jars.join(', ') || 'none'}. Delete the old ones.`);
  return join(target, jars[0]!);
}

async function untilUp(what: string, url: string, server: ChildProcess) {
  const deadline = Date.now() + 90_000;
  while (server.exitCode === null && server.signalCode === null && Date.now() < deadline) {
    if (await fetch(url).then((response) => response.ok, () => false)) return;
    await new Promise((resolve) => setTimeout(resolve, 250));
  }
  throw new Error(`The ${what} didn't start.`);
}

/** Playwright's global setup. What it returns runs after the last test, also when tests failed. */
export default async function start() {
  await requireFreePorts();

  const servers: ChildProcess[] = [];
  let stopped = false;
  // Nothing in it waits, so it also works while the process is exiting. There is no data to save, so nothing needs to
  // shut down politely.
  const stop = () => {
    if (stopped) return;
    stopped = true;
    for (const server of servers) server.kill('SIGKILL');
    execSync(`${DOCKER.command} down --volumes --timeout 0`, { cwd: DOCKER.cwd, stdio: 'pipe' });
  };
  process.once('exit', stop); // For Ctrl+C before this function has returned.

  try {
    const windows = process.platform === 'win32';
    await build('API', `${windows ? '.\\mvnw.cmd' : './mvnw'} -B -q -Dmaven.test.skip=true package`, BACKEND);
    await build('app', 'npx vite build', FRONTEND);

    console.log('Starting PostgreSQL, Mailpit, the API and the app');
    await compose('up --detach --wait --force-recreate');

    // Not the developer's environment: it may point to a real database or a real mail server.
    const { SystemRoot, TEMP, TMP, JAVA_HOME } = process.env;
    const api = spawn(JAVA_HOME ? join(JAVA_HOME, 'bin', 'java') : 'java', ['-Xmx384m', '-jar', packagedApi()], {
      env: {
        ...(windows ? { SystemRoot, TEMP, TMP } : { PATH: process.env.PATH }),
        SPRING_PROFILES_ACTIVE: 'local',
        SERVER_ADDRESS: HOST,
        PORT: String(PORTS.api),
        DB_URL: `jdbc:postgresql://${HOST}:${PORTS.database}/qirsh`,
        MAIL_HOST: HOST,
        MAIL_PORT: String(PORTS.smtp),
        APP_URL: APP,
        APP_SCHEDULED_PAYMENTS_PAY_EVERY: '1s',
      },
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    servers.push(api);
    mkdirSync(join(FRONTEND, 'test-results'), { recursive: true });
    const log = createWriteStream(API_LOG);
    api.stdout.pipe(log);
    api.stderr.pipe(log);
    api.once('error', (error) => log.write(String(error)));
    await untilUp('API', `${API}/actuator/health`, api).catch((error: Error) => {
      throw new Error(`${error.message}\n${readFileSync(API_LOG, 'utf8').slice(-4000)}`);
    });

    const vite = join(FRONTEND, 'node_modules', 'vite', 'bin', 'vite.js'); // Not through npx, so that stopping it stops the server.
    const app = spawn(process.execPath, [vite, 'preview', '--host', HOST, '--port', String(PORTS.app), '--strictPort'],
      { cwd: FRONTEND, env: { ...process.env, API_URL: API }, stdio: ['ignore', 'ignore', 'inherit'] });
    servers.push(app);
    await untilUp('app', APP, app);
  } catch (error) {
    try {
      stop();
    } catch {
      // Without Docker, stopping fails too. What went wrong first says more.
    }
    throw error;
  }
  return stop;
}

/** Asks the tests' own database. */
export async function sql(query: string): Promise<string> {
  return (await compose('exec -T postgres psql -U qirsh -d qirsh -v ON_ERROR_STOP=1 -qtA', query)).trim();
}

/** For tests of the admins' list, which is about everyone. */
export const forgetHeldPayments = async (): Promise<void> => {
  await sql('update payment_requests set held_transfer_id = null; delete from held_transfers;');
};
