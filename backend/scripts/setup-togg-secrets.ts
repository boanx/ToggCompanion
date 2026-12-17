import { createHash, randomBytes } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { createInterface } from 'node:readline/promises';
import { stdin as input, stdout as output } from 'node:process';
import {
  DEFAULT_TOGG_VEHICLE_INFO_ENDPOINT,
  TOGG_AUTH_CLIENT_ID,
  TOGG_AUTH_SCOPES,
  TOGG_TOKEN_ENDPOINT,
} from '../src/providers/live-telemetry-provider.ts';
import { parseToggVehicleInfoSample } from '../src/providers/togg-cloud-parser.ts';

const AUTH_ENDPOINT =
  'https://toggid.togg.cloud/auth/realms/toggid/protocol/openid-connect/auth';
const REDIRECT_URI = 'superapp://prod/callback';
const DEMO_VIN = 'NL1CFB0P800100522';

function base64Url(buf: Buffer): string {
  return buf.toString('base64').replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/g, '');
}

function generatePkcePair(): { verifier: string; challenge: string } {
  const verifier = base64Url(randomBytes(32));
  const challenge = base64Url(createHash('sha256').update(verifier, 'ascii').digest());
  return { verifier, challenge };
}

function buildAuthUrl(codeChallenge: string): string {
  const params = new URLSearchParams({
    client_id: TOGG_AUTH_CLIENT_ID,
    redirect_uri: REDIRECT_URI,
    response_type: 'code',
    scope: TOGG_AUTH_SCOPES,
    code_challenge: codeChallenge,
    code_challenge_method: 'S256',
  });
  return `${AUTH_ENDPOINT}?${params.toString()}`;
}

function extractAuthCode(rawInput: string): string | null {
  const trimmed = rawInput.trim();
  if (!trimmed) return null;
  if (trimmed.includes('://') || trimmed.includes('code=')) {
    try {
      const normalized = trimmed.includes('://') ? trimmed : `https://dummy/?${trimmed}`;
      const u = new URL(normalized);
      const code = u.searchParams.get('code');
      if (code && code.trim().length > 0) return code.trim();
    } catch {
      const m = trimmed.match(/[?&]code=([^&\s]+)/);
      if (m && m[1]) return decodeURIComponent(m[1]);
    }
  }
  return trimmed;
}

async function exchangeAuthCode(
  code: string,
  codeVerifier: string
): Promise<{ accessToken: string; refreshToken: string }> {
  const body = new URLSearchParams({
    grant_type: 'authorization_code',
    client_id: TOGG_AUTH_CLIENT_ID,
    redirect_uri: REDIRECT_URI,
    code,
    code_verifier: codeVerifier,
  });

  const res = await fetch(TOGG_TOKEN_ENDPOINT, {
    method: 'POST',
    redirect: 'manual',
    headers: {
      'content-type': 'application/x-www-form-urlencoded',
      accept: 'application/json',
      'user-agent': 'Trumore/2.1.25 (Linux; Android 15; SM-S938B)',
    },
    body: body.toString(),
  });

  const text = await res.text();
  if (!res.ok) {
    throw new Error(`Togg ID kod takası başarısız (HTTP ${res.status}).`);
  }
  const json = JSON.parse(text) as { access_token?: string; refresh_token?: string };
  if (!json.access_token || !json.refresh_token) {
    throw new Error('Togg ID yanıtında access_token veya offline refresh_token bulunamadı.');
  }
  return {
    accessToken: json.access_token.trim(),
    refreshToken: json.refresh_token.trim(),
  };
}

async function exchangeRefreshToken(refreshToken: string): Promise<{
  accessToken: string;
  refreshToken: string;
}> {
  const body = new URLSearchParams({
    grant_type: 'refresh_token',
    client_id: TOGG_AUTH_CLIENT_ID,
    refresh_token: refreshToken,
  });

  const res = await fetch(TOGG_TOKEN_ENDPOINT, {
    method: 'POST',
    redirect: 'manual',
    headers: {
      'content-type': 'application/x-www-form-urlencoded',
      accept: 'application/json',
      'user-agent': 'Trumore/2.1.25 (Linux; Android 15; SM-S938B)',
    },
    body: body.toString(),
  });

  const text = await res.text();
  if (!res.ok) {
    throw new Error(`Refresh token doğrulaması başarısız (HTTP ${res.status}).`);
  }
  const json = JSON.parse(text) as { access_token?: string; refresh_token?: string };
  if (!json.access_token) {
    throw new Error('Togg ID yanıtında access_token bulunamadı.');
  }
  return {
    accessToken: json.access_token.trim(),
    refreshToken: (json.refresh_token || refreshToken).trim(),
  };
}

async function verifyReadOnlyVehicleFetch(
  accessToken: string,
  vin: string,
  ownerId: string
): Promise<void> {
  const base = ownerId
    ? DEFAULT_TOGG_VEHICLE_INFO_ENDPOINT.replace('/VehicleInfo', '/FriendVehicleInfo')
    : DEFAULT_TOGG_VEHICLE_INFO_ENDPOINT;
  const u = new URL(base);
  if (ownerId) u.searchParams.set('ownerId', ownerId);
  u.searchParams.set('vin', vin);

  const res = await fetch(u.toString(), {
    method: 'GET',
    redirect: 'manual',
    headers: {
      accept: 'application/json',
      'user-agent': 'Trumore Home Widget',
      'x-app-version': '661',
      authorization: `Bearer ${accessToken}`,
    },
  });

  const body = await res.text();
  if (!res.ok) {
    throw new Error(`Salt okunur VehicleInfo kontrolü başarısız (HTTP ${res.status}). VIN ve hesap yetkisini kontrol edin.`);
  }
  const sample = parseToggVehicleInfoSample(body);
  console.log(
    `\n✓ Salt okunur Togg Cloud bağlantısı doğrulandı! (Durum: ${sample.powerState}, Odometre: ${sample.odometerKm ?? '—'} km, Dış sıcaklık: ${sample.outsideTempC ?? '—'} °C)`
  );
}

function isWranglerLoggedIn(): boolean {
  const cmd = process.platform === 'win32' ? 'npx.cmd' : 'npx';
  const res = spawnSync(cmd, ['--yes', 'wrangler', 'whoami'], {
    encoding: 'utf8',
    stdio: 'pipe',
  });
  return res.status === 0 && !String(res.stdout).includes('You are not authenticated');
}

function putWranglerSecret(name: string, value: string): boolean {
  const cmd = process.platform === 'win32' ? 'npx.cmd' : 'npx';
  // Pass secret exclusively via stdin — never via command-line arguments!
  const res = spawnSync(cmd, ['--yes', 'wrangler', 'secret', 'put', name], {
    input: `${value}\n`,
    encoding: 'utf8',
    stdio: ['pipe', 'inherit', 'inherit'],
  });
  return res.status === 0;
}

async function main() {
  const rl = createInterface({ input, output });
  try {
    console.log('\n=== Togg Cloud Salt Okunur Cloudflare Worker Secrets Kurulumu ===\n');
    console.log(
      'Bu yardımcı yalnızca yerel terminalinizde çalışır; kimlik bilgilerinizi Git deposuna veya günlüklere yazmaz.\n'
    );

    const vinRaw = await rl.question('1) 17 haneli araç şasi numaranız (VIN, örn. NL1...): ');
    const vin = vinRaw.trim().toUpperCase();
    if (vin.length !== 17 || vin === DEMO_VIN || !/^[A-HJ-NPR-Z0-9]{17}$/.test(vin)) {
      throw new Error('Geçersiz 17 haneli VIN numarası.');
    }

    const ownerIdRaw = await rl.question(
      '2) Paylaşılan araç için Owner ID (kendi aracınız ise boş bırakıp Enter basın): '
    );
    const ownerId = ownerIdRaw.trim();

    const modeRaw = await rl.question(
      '3) Giriş yöntemi seçin — [1] Yeni bağımsız Togg ID PKCE tarayıcı girişi (Önerilen), [2] Hazır TOGG_REFRESH_TOKEN gir: '
    );

    let tokens: { accessToken: string; refreshToken: string };
    if (modeRaw.trim() === '2') {
      const existingRefresh = (await rl.question('   TOGG_REFRESH_TOKEN değerini yapıştırın: ')).trim();
      if (!existingRefresh) throw new Error('TOGG_REFRESH_TOKEN boş olamaz.');
      tokens = await exchangeRefreshToken(existingRefresh);
    } else {
      const pkce = generatePkcePair();
      const authUrl = buildAuthUrl(pkce.challenge);
      console.log('\nTarayıcınızda Geliştirici Araçları (F12 → Ağ / Network) sekmesini açıp şu adrese gidin:\n');
      console.log(authUrl);
      console.log(
        '\nTogg ID ile giriş yaptıktan sonra yönlendirilen "superapp://prod/callback?..." adresini (veya yalnız code=... değerini) kopyalayın.\n'
      );
      const callbackInput = await rl.question('   Yönlendirme URL veya authorization code: ');
      const code = extractAuthCode(callbackInput);
      if (!code) throw new Error('Authorization code okunamadı.');
      tokens = await exchangeAuthCode(code, pkce.verifier);
    }

    await verifyReadOnlyVehicleFetch(tokens.accessToken, vin, ownerId);

    const wranglerReady = isWranglerLoggedIn();
    if (wranglerReady) {
      const uploadAnswer = await rl.question(
        '\nWrangler oturumu açık. TOGG_VIN ve TOGG_REFRESH_TOKEN şimdi doğrudan Cloudflare Worker Secrets olarak yüklensin mi? [E/h]: '
      );
      if (uploadAnswer.trim().toLowerCase() !== 'h') {
        const okVin = putWranglerSecret('TOGG_VIN', vin);
        const okRef = putWranglerSecret('TOGG_REFRESH_TOKEN', tokens.refreshToken);
        const okOwner = ownerId ? putWranglerSecret('TOGG_OWNER_ID', ownerId) : true;
        if (okVin && okRef && okOwner) {
          console.log(
            '\n✓ Tüm Worker Secrets Cloudflare üzerine şifreli olarak kaydedildi. 1 dakika içinde ilk canlı araç yoklaması başlayacaktır.'
          );
          return;
        }
        console.log('\n! Wrangler secret yüklemesinde hata oluştu; aşağıdaki Cloudflare Panel adımlarını kullanabilirsiniz.');
      }
    } else {
      console.log('\nYerel Wrangler oturumu açık değil (isterseniz önce `npx wrangler login` çalıştırabilirsiniz).');
    }

    console.log('\nAlternatif olarak Cloudflare Dashboard üzerinden şu şifreli Secret değişkenlerini ekleyin:');
    console.log('  Cloudflare Dashboard → Workers & Pages → togg-companion-trip-efficiency → Settings → Variables and Secrets → Add (Type: Secret)');
    console.log(`  • TOGG_VIN = ${vin}`);
    if (ownerId) {
      console.log(`  • TOGG_OWNER_ID = ${ownerId}`);
    }
    console.log('  • TOGG_REFRESH_TOKEN = (aşağıdaki satırda gösterilen yeni offline yenileme anahtarı)');
    console.log(`\n${tokens.refreshToken}\n`);
    console.log('Not: Anahtarlar kaydedildikten sonraki 1 dakika içinde Worker otomatik canlı yoklamaya başlar.');
  } finally {
    rl.close();
  }
}

main().catch((err) => {
  console.error(`\nHata: ${err instanceof Error ? err.message : String(err)}`);
  process.exit(1);
});
