import { createServer } from 'node:http';
import { readFileSync, existsSync } from 'node:fs';
import { join, extname, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { randomBytes } from 'node:crypto';
import { LocalSqliteD1Database } from '../src/db/sqlite-d1-adapter.ts';
import { handleFetch } from '../src/index.ts';
import {
  buildDemoFleetBlueprints,
  buildSyntheticDriveSteps,
  ScriptedSyntheticTelemetryProvider,
} from '../src/providers/synthetic-fixtures.ts';
import { runScheduledPollTick } from '../src/polling/polling-engine.ts';
import type { AssetsFetcher, Env } from '../src/types.ts';

const __dirname = dirname(fileURLToPath(import.meta.url));
const backendRoot = join(__dirname, '..');
const publicDir = join(backendRoot, 'public');
const migrationFiles = [
  join(backendRoot, 'migrations', '0001_init.sql'),
  join(backendRoot, 'migrations', '0002_live_oauth_session.sql'),
  join(backendRoot, 'migrations', '0003_live_vehicle_snapshot.sql'),
  join(backendRoot, 'migrations', '0004_live_vehicle_config.sql'),
  join(backendRoot, 'migrations', '0005_live_trip_tracking.sql'),
  join(backendRoot, 'migrations', '0006_cloud_abrp_and_drive_watch.sql'),
  join(backendRoot, 'migrations', '0007_charging_costs.sql'),
  join(backendRoot, 'migrations', '0008_weekly_efficiency_curve.sql'),
];

function loadDevToken(): string {
  if (process.env.TRIP_API_TOKEN && process.env.TRIP_API_TOKEN.trim().length >= 12) {
    return process.env.TRIP_API_TOKEN.trim();
  }
  const devVarsPath = join(backendRoot, '.dev.vars');
  if (existsSync(devVarsPath)) {
    const content = readFileSync(devVarsPath, 'utf8');
    for (const line of content.split(/\r?\n/)) {
      const m = line.match(/^\s*TRIP_API_TOKEN\s*=\s*(.+?)\s*$/);
      if (m && m[1].replace(/^["']|["']$/g, '').length >= 12) {
        return m[1].replace(/^["']|["']$/g, '');
      }
    }
  }
  // Ephemeral random token per local demo run when not configured in .dev.vars
  return `demo-${randomBytes(16).toString('hex')}`;
}

export async function seedSyntheticFleetIntoD1(db: LocalSqliteD1Database): Promise<number> {
  const blueprints = buildDemoFleetBlueprints();
  let ingestedCount = 0;

  for (const bp of blueprints) {
    const samples = buildSyntheticDriveSteps(bp);
    const provider = new ScriptedSyntheticTelemetryProvider(
      samples.map((s) => ({ sample: s })),
      'synthetic-demo-t10f'
    );

    // Force poller_state ready for next blueprint's start timestamp
    await db
      .prepare('UPDATE poller_state SET next_poll_at_ms = 0, lease_expires_at_ms = 0 WHERE id = ?')
      .bind(provider.sourceKey)
      .run();

    for (const sample of samples) {
      const outcome = await runScheduledPollTick(db, provider, {
        nowMs: sample.vehicleMeasuredAtMs + 2_000,
        timeoutMs: 2_000,
      });
      if (outcome.recordedTripId) {
        ingestedCount += 1;
      }
    }
  }
  return ingestedCount;
}

const MIME_TYPES: Record<string, string> = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
};

const staticAssets: AssetsFetcher = {
  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const relPath = url.pathname === '/' ? 'index.html' : url.pathname.replace(/^\/+/, '');
    if (relPath.includes('..')) {
      return new Response('Forbidden', { status: 403 });
    }
    const diskPath = join(publicDir, relPath);
    if (!existsSync(diskPath)) {
      return new Response('Not Found', { status: 404 });
    }
    const bytes = readFileSync(diskPath);
    const mime = MIME_TYPES[extname(diskPath).toLowerCase()] ?? 'application/octet-stream';
    return new Response(bytes, {
      status: 200,
      headers: {
        'content-type': mime,
        'x-content-type-options': 'nosniff',
      },
    });
  },
};

async function startLocalDemo() {
  const port = Number(process.env.PORT ?? '8787');
  const smokeOnly = process.argv.includes('--smoke');
  const apiToken = loadDevToken();

  const db = new LocalSqliteD1Database(':memory:');
  for (const file of migrationFiles) {
    db.applyMigrationFile(file);
  }
  const seeded = await seedSyntheticFleetIntoD1(db);

  const env: Env = {
    DB: db,
    ASSETS: staticAssets,
    TRIP_API_TOKEN: apiToken,
    TELEMETRY_PROVIDER: 'synthetic',
  };

  if (smokeOnly) {
    const unauth = await handleFetch(new Request('http://127.0.0.1:8787/api/v1/trips'), env);
    const listRes = await handleFetch(
      new Request('http://127.0.0.1:8787/api/v1/trips', {
        headers: { authorization: `Bearer ${apiToken}` },
      }),
      env
    );
    const listBody = (await listRes.json()) as { trips: Array<{ id: string; efficiencyScore: number | null; dataStatusLabel: string }> };
    const htmlRes = await handleFetch(new Request('http://127.0.0.1:8787/'), env);
    console.log(
      JSON.stringify({
        smoke: 'OK',
        seededTrips: seeded,
        unauthStatus: unauth.status,
        authStatus: listRes.status,
        returnedTrips: listBody.trips.length,
        dashboardHtmlStatus: htmlRes.status,
        sampleStatuses: listBody.trips.slice(0, 5).map((t) => ({
          id: t.id,
          score: t.efficiencyScore,
          status: t.dataStatusLabel,
        })),
      })
    );
    db.close();
    return;
  }

  const server = createServer(async (req, res) => {
    try {
      const fullUrl = `http://${req.headers.host ?? `127.0.0.1:${port}`}${req.url ?? '/'}`;
      const headers = new Headers();
      for (const [k, v] of Object.entries(req.headers)) {
        if (typeof v === 'string') headers.set(k, v);
      }
      const webReq = new Request(fullUrl, { method: req.method ?? 'GET', headers });
      const webRes = await handleFetch(webReq, env);
      res.statusCode = webRes.status;
      webRes.headers.forEach((value, key) => res.setHeader(key, value));
      const buf = Buffer.from(await webRes.arrayBuffer());
      res.end(buf);
    } catch {
      res.statusCode = 500;
      res.end(JSON.stringify({ error: 'Internal demo server error' }));
    }
  });

  server.listen(port, '127.0.0.1', () => {
    console.log(`Togg Trip History & Efficiency local demo listening on http://127.0.0.1:${port}`);
    console.log(`Seeded synthetic trips: ${seeded}`);
    console.log(`Read-only API token for this session: ${apiToken}`);
  });
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  startLocalDemo().catch((err) => {
    console.error(err);
    process.exit(1);
  });
}
