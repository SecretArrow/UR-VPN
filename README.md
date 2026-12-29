# UR VPN — Android (Java) + JS Bridge + Dashboard

Repo: `SecretArrow/UR-VPN`. CI/CD: GitHub Actions (`ci.yml`, `e2e.yml`, `release.yml`).

Aplikasi Android **native Java** yang menanamkan *URnetwork SDK* (gomobile AAR, `com.bringyour.sdk`)
untuk membuat **tunnel in-app**: trafik aplikasi ini — termasuk permintaan `fetch` dari JavaScript
lewat **JS bridge** — keluar melalui jaringan URnetwork dengan IP exit yang bisa Anda pilih
negara/wilayah/kota/provider-nya.

> Status build (2026-12-29): **APK debug berhasil dibangun** (`gradlew assembleDebug`) dan **40 unit test
> lulus**. AAR SDK (`app/libs/URnetworkSdk.aar`, 3 ABI) sudah disertakan, dibangun dari `github.com/urnetwork/sdk`
> hari itu; `io.ur:urnetwork-android` memang belum diterbitkan di Maven Central. Untuk membangun ulang AAR:
> `scripts/build-aar.sh`.

## Fitur

| Fitur | Keterangan |
|---|---|
| **Dashboard lengkap** | Status, durasi sesi, grafik kecepatan (turun/naik, ~2 menit rolling), kualitas & antrean dari SDK, total RX/TX, **detail tiap server**: negara + bendera, kota/wilayah, ID, label keluarga IP (v4/v6/dual), lama terhubung, rute (langsung/via extender), komposisi jendela (IPv6/UDP), statistik blokir, riwayat IP terakhir. |
| **Multi API key + rotasi** | Tambah banyak key (nama bebas), pilih dengan **checkbox**: satu key dipakai langsung; beberapa key dicentang → **round-robin** per koneksi / per "IP baru". Semua key tersimpan terenkripsi (Keystore). |
| **Latar belakang + notifikasi** | Foreground service (`dataSync|specialUse`) dengan notifikasi status live: IP exit, ▼/▲ kecepatan, durasi, aksi **Putuskan** & **IP baru** langsung dari notifikasi. Izin notifikasi mengikuti alur runtime 3-langkah. |
| Tunnel in-app (tanpa VpnService) | Hanya trafik app ini yang lewat URnetwork; aplikasi lain tidak terpengaruh. Tidak butuh izin selain `INTERNET`. |
| **Mode aman terkunci** | Mode berbagi koneksi (provider) **selalu mati**, jalur *direct* (bocor IP asli) **selalu mati**, enkripsi post-quantum **selalu on**. Dicek setiap detik; gagal → koneksi diputus. |
| Pilih lokasi | Negara / wilayah / kota (115 negara saat pengujian) + **provider (node exit)** spesifik. |
| **Hindari IP yang sudah dipakai** | Setelah terhubung, app membaca IP exit lewat tunnel. Jika IP ada di riwayat → pindah ke provider lain (maks. N percobaan). Pada network UR Pro, fitur *Unique IP* asli SDK ikut diaktifkan (`RotateUniqueIp`). |
| Ganti IP (rotate) | Tombol "Ganti IP" / `UrBridge.rotate()`. |
| Blokir iklan/tracker/malware | `SetBlockerEnabled` SDK (default on). |
| JS Bridge | `window.UrBridge` untuk JS di WebView Anda: `connect`, `listLocations`, `listProviders`, `fetch`, `getExitIp`, `rotate`, `getHistory`… Fail-closed: tidak pernah jatuh ke koneksi biasa. |
| Kredensial aman | Mode **token server** (API key di server Anda) atau **API key** (disimpan terenkripsi Android Keystore). Tidak ada kunci di source/APK, tidak masuk backup. |
| Ketahanan | Semua panggilan SDK dibungkus try/catch, pekerjaan di worker thread, WebView dengan allowlist, `onRenderProcessGone` ditangani, crash log tanpa kredensial. |

## Struktur

```
urvpn-android/
├─ app/src/main/java/dev/urvpn/tunnel/
│  ├─ core/      TunnelController (orkestrator), TunnelSession (SDK), Provisioner (API),
│  │             TunnelHttp (HTTP/1.1 lewat socket tunnel), UrlPolicy, FreshIpPolicy, ExitIpHistory,
│  │             SecretStore (Keystore), Jwt, BytesFormat, LocationEntry/ProviderEntry
│  ├─ bridge/    UrBridge (@JavascriptInterface), BridgeWebViewClient, BridgePolicy
│  ├─ ui/        MainActivity, HomeFragment, LocationsFragment, BridgeFragment, SettingsFragment
│  └─ UrVpnApp   crash handler
├─ app/src/main/assets/bridge.html   halaman demo JS bridge
├─ app/src/test/                     unit test JVM (format byte, kebijakan URL, parser HTTP, …)
├─ token-server/server.js            token server Node.js (tanpa dependensi) — mode yang disarankan
├─ scripts/build-aar.sh              membangun URnetworkSdk.aar dari source SDK
└─ docs/SECURITY-REVIEW.md           tinjauan keamanan/privasi URnetwork
```

## 1. Bangun SDK AAR (opsional: sudah disertakan)

`app/libs/URnetworkSdk.aar` sudah ada di proyek ini; lewati bagian ini kecuali ingin memperbarui SDK.
SDK Android URnetwork belum ada di Maven. Dari macOS/Linux (butuh Go 1.27, JDK 17+, Android SDK +
NDK r29, `make`, `git`; `init_tools` memasang gomobile/checksec versi terpin):

```sh
UR_WORK=~/ur-src ANDROID_HOME=$HOME/Android/Sdk \
ANDROID_NDK_HOME=$HOME/Android/Sdk/ndk/29.0.14206865 scripts/build-aar.sh
# disk kecil? SEQUENTIAL=1 scripts/build-aar.sh  (satu ABI per build, lalu digabung)
```

Hasilnya: `app/libs/URnetworkSdk.aar` (arm64-v8a, armeabi-v7a, x86_64). Alternatif: taruh AAR
dari build lain di `app/libs/`, atau `-PurnetworkSdkAar=/path/URnetworkSdk.aar`.

## 2. Bangun aplikasi

```sh
gradle assembleDebug          # atau: buka folder urvpn-android di Android Studio ▶ Run
gradle testDebugUnitTest      # unit test JVM tanpa jaringan/kredensial
```

`app/build.gradle` sengaja **gagal** dengan pesan jelas bila AAR belum ada. AAR
(`app/libs/URnetworkSdk.aar`, 3 ABI, dibangun dari `github.com/urnetwork/sdk`) ikut dalam repo.

## CI/CD (GitHub Actions)

| Workflow | Pemicu | Isi |
|---|---|---|
| `ci.yml` | push/PR ke `main` | `testDebugUnitTest` + `lintDebug` (unit test + lint) dan `assembleDebug`; laporan di-artifact. Cache Gradle via `setup-java`. |
| `e2e.yml` | push `main` (path `app/**`) atau manual | `connectedDebugAndroidTest` di emulator API 30 (KVM). |
| `release.yml` | tag `v*` atau manual (input versi) | decode keystore dari **Secrets** → `testDebugUnitTest` + `assembleRelease` (per-ABI + universal) → verifikasi `apksigner` → release GitHub berisi `UR-VPN_<versi>_<abi>.apk` + `SHA256SUMS.txt`. |

Secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Keystore **tidak pernah**
ada di repo/log; `*.jks` di-gitignore. Membuat rilis: `gh release` otomatis saat tag, atau jalankan
"Release" dengan input versi (mis. `1.0.1`) → tag `v1.0.1` + APK `UR-VPN_1.0.1_arm64-v8a.apk`,
`UR-VPN_1.0.1_armeabi-v7a.apk`, `UR-VPN_1.0.1_x86_64.apk`, `UR-VPN_1.0.1_universal.apk`.

## 3. Kredensial

### Mode A — Token server (disarankan untuk produksi)

API key **tidak pernah masuk HP**. App meminta client JWT ke server Anda:

```sh
umask 077; mkdir -p ~/ur-token && cd ~/ur-token
export URNETWORK_ROOT_JWT='urn_…'                       # API key Anda
export URNETWORK_CLIENT_MAP=~/ur-token/map.json
export URNETWORK_DEMO_SESSIONS=~/ur-token/sessions.json
echo "{\"version\":1,\"sessions\":{\"$(node server.js --print-session)\":\"alice\"}}" > $URNETWORK_DEMO_SESSIONS
node server.js --self-test      # 13 pemeriksaan tanpa kredensial/jaringan
node server.js                  # http://127.0.0.1:8790 — pasang HTTPS di depannya
```

Di app: **Pengaturan → Token server** → URL (`https://…`; debug build juga menerima
`http://10.0.2.2:8790` dari emulator) + token sesi → Simpan. Setiap instalasi mendapat client
sendiri (`user:<sesi>:<installation-id>`), maks. 5 instalasi per sesi (dapat diubah).

### Mode B — API key (pribadi/uji coba)

**Pengaturan → API key URnetwork** → tempel `urn_…` → Simpan → Uji. App membuat client sendiri
(`POST /network/auth-client`), menyimpan JWT terenkripsi. Ingat: API key = kredensial root network;
jangan tanam di APK yang disebarluaskan.

## 4. Pemakaian

1. **Utama** → **Hubungkan**. Status: Berhenti → Menyiapkan → Menghubungkan → **Terhubung**.
2. **Lokasi**: cari ("Jakarta", "Japan") → pilih → pilih provider atau *Otomatis*.
3. IP exit tampil di kartu utama; label **IP baru** / **sudah pernah dipakai**.
4. **JS Bridge**: halaman demo bawaan + referensi API. Untuk JS di situs Anda, isi *Asal halaman
   yang boleh memakai bridge* di Pengaturan (satu origin per baris).

### API JS bridge (ringkas)

Semua method di `window.UrBridge`, mengembalikan string JSON `{"ok":true,…}` atau
`{"ok":false,"error":{"code","message"}}`:

| Method | Hasil |
|---|---|
| `getState()` | `{state:{status, exit_ip, exit_ip_fresh, provider_label, rx_bytes, tx_bytes, shared_bytes, share_mode_off, allow_direct_off, post_quantum, avoid_used_ip, destination…}}` |
| `connect(opts)` | `opts = {location:{type:"best_available"\|…"country",location_id}, provider_id?, wait?, timeout_ms?}` |
| `waitForConnection(opts)` | `{state}`; `timeout:true` bila belum selesai |
| `disconnect()` · `rotate()` | `{state}` |
| `listLocations(query)` | `{locations:[{type,location_id,name,city,region,country,country_code,provider_count}]}` |
| `listProviders(locationId)` | `{providers:[{client_id,city,region,country_code,estimated_bytes_per_second,tier,ip_family}]}` |
| `fetch(req)` | `req={method,url,headers,body\|body_base64,timeout_ms,max_body_bytes,follow_redirects}` → `{status,headers,body,body_base64,url,elapsed_ms,truncated}` |
| `getExitIp()` · `getHistory()` · `clearHistory()` | `{ip,fresh,checked_at}` · `{history:[{ip,last_seen}]}` · `{}` |

Perubahan status didorong ke `window.UrTunnel.onState(state)` bila halaman mendefinisikannya.

Contoh di JS Anda:

```js
const s = JSON.parse(UrBridge.connect(JSON.stringify({ location: { type: "country", location_id: "<id>" }, wait: true })));
const r = JSON.parse(UrBridge.fetch(JSON.stringify({ url: "https://api.ipify.org?format=json" })));
console.log(JSON.parse(r.body).ip);   // IP exit
```

### Cara kerja "hindari IP yang sudah dipakai"

URnetwork tidak pernah memberitahu IP exit sebelum terhubung. Maka: sambungkan → minta IP lewat
tunnel (`api.ipify.org`, fallback `checkip.amazonaws.com`, `api64.ipify.org`) → cek riwayat
(default 30 hari) → bila pernah dipakai: `SetDestination` ke provider lain dari `find-providers2`
(provider yang sudah dicoba dikecualikan) → ulang hingga `max_attempts`. Bila semua pernah
dipakai, koneksi tetap dipertahankan dengan label **sudah pernah dipakai** dan `exit_ip_fresh:false`
agar skrip Anda dapat memutuskan. Di UR Pro: `UniqueIp=true` + `rotateUniqueIp()`.

## Catatan & batasan

- `fetch` adalah HTTP/1.1 (dengan gzip & redirect); HTTP/2 tidak dinegosiasikan. Maks. body default 2 MB.
- Hostname **tidak** di-resolve di perangkat: resolusi terjadi di sisi exit (DNS tidak bocor ke jaringan lokal).
- Mode *Unique IP* native, exit *residential*, dan data cap Embed memerlukan UR Pro / Embed aktif.
- Penilaian keamanan URnetwork: lihat `docs/SECURITY-REVIEW.md`. Ringkas: aman untuk privasi
  sehari-hari selama direct mati, PQ on, sharing mati — ketiganya dipaksa app ini.
