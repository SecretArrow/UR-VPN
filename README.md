# UR VPN — Android 100% Native (Java) + Dashboard

Repo: `SecretArrow/UR-VPN`. CI/CD: GitHub Actions (`ci.yml`, `e2e.yml`, `release.yml`).

Aplikasi Android **100% native Java** (tanpa WebView/JS di mana pun) yang menanamkan *URnetwork SDK*
(gomobile AAR, `com.bringyour.sdk`) sebagai **VPN Android sungguhan** (`VpnService` + antarmuka TUN):
semua aplikasi di ponsel — bukan hanya app ini — keluar melalui jaringan URnetwork dengan IP exit yang
bisa Anda pilih negara/wilayah/kota/provider-nya, lengkap dengan ikon kunci VPN, entri di
Pengaturan → VPN, dukungan *Always-on VPN*, dan *kill switch* bawaan (saat VPN aktif, trafik publik
yang tidak lewat tunnel tidak akan keluar). Jaringan lokal (router, printer, cast) tetap langsung
sesuai daftar eksklusi resmi SDK; trafik app sendiri dikeluarkan dari TUN agar koneksi SDK tidak
berputar ke dalam tunnel.

> Status build (2026-12-31, v1.2.0): semua build/test/jalan lewat **GitHub Actions** (unit + lint + debug,
> instrumented di emulator, rilis APK bertanda tangan per ABI). AAR SDK (`app/libs/URnetworkSdk.aar`, 3 ABI)
> disertakan, dibangun dari `github.com/urnetwork/sdk`; `io.ur:urnetwork-android` belum diterbitkan di
> Maven Central. Membangun ulang AAR: `scripts/build-aar.sh`.

## Fitur

| Fitur | Keterangan |
|---|---|
| **Dashboard lengkap** | Status, durasi sesi, grafik kecepatan (turun/naik, ~2 menit rolling), kualitas & antrean dari SDK, total RX/TX, **detail tiap server**: negara + bendera, kota/wilayah, ID, label keluarga IP (v4/v6/dual), lama terhubung, rute (langsung/via extender), komposisi jendela (IPv6/UDP), statistik blokir, riwayat IP terakhir. |
| **Multi API key + rotasi** | Tambah banyak key (nama bebas), pilih dengan **checkbox**: satu key dipakai langsung; beberapa key dicentang → **round-robin** per koneksi / per "IP baru". Semua key tersimpan terenkripsi (Keystore). |
| **Latar belakang + notifikasi** | Foreground service (`dataSync|specialUse`) dengan notifikasi status live: IP exit, ▼/▲ kecepatan, durasi, aksi **Putuskan** & **IP baru** langsung dari notifikasi. Izin notifikasi mengikuti alur runtime 3-langkah. |
| **VPN perangkat penuh (VpnService)** | Ikon kunci VPN di status bar, terdaftar di Pengaturan → VPN, *Always-on VPN* didukung. Paket TUN dikonfigurasi dari SDK (`tunnelLocalAddress`, DNS mask, MTU 1280, route capture) dan dijembatani dua arah: TUN → `DeviceLocal.sendPacket` → NAT SDK → exit provider, dan balasan → listener `ReceivePacket` → TUN. Bisa dimatikan per-app di Pengaturan (mode in-app). |
| Kill switch | Selama TUN aktif, trafik publik hanya bisa lewat tunnel: window provider hilang = aplikasi lain gagal terhubung (fail-closed), bukan bocor ke IP asli. |
| **Mode aman terkunci** | Mode berbagi koneksi (provider) **selalu mati**, jalur *direct* (bocor IP asli) **selalu mati**, enkripsi post-quantum **selalu on**. Dicek setiap detik; gagal → koneksi diputus. |
| Pilih lokasi | Negara / wilayah / kota (115 negara saat pengujian). **Ketuk lokasi = langsung dipakai**: tujuan tersimpan dan VPN langsung tersambung ke sana (tab Home terbuka otomatis). Ingin node spesifik? Ketuk chip jumlah provider di baris lokasi — pilih node, atau **Coba lagi** bila daftar gagal dimuat (pemakaian lokasi tidak pernah terblokir oleh daftar node). |
| **Hindari IP yang sudah dipakai** | Setelah terhubung, app membaca IP exit lewat tunnel. Jika IP ada di riwayat → pindah ke provider lain (maks. N percobaan). Pada network UR Pro, fitur *Unique IP* asli SDK ikut diaktifkan (`RotateUniqueIp`). |
| Ganti IP (rotate) | Tombol "Ganti IP" di dashboard / notifikasi; `TunnelController.rotate()`. |
| **Proxy hotspot (tethering)** | Perangkat yang dihubungkan lewat hotspot Wi-Fi atau USB tethering tidak otomatis ikut tunnel: Android, tanpa akses root, tidak meneruskan trafik tether ke VPN aplikasi. Mereka ikut tunnel lewat proxy HTTP/SOCKS5 SDK yang berjalan di alamat antarmuka tether (USB terdeteksi seandal mungkin: nama `usb<N>` apa pun, broadcast sticky, laporan ulang beruntun); atur proxy manual di PC/perangkat dengan alamat, port, username dan password yang ditampilkan, tiap antarmuka punya barisnya sendiri dengan tombol salin. Diuji tiap push dengan sesi nyata di emulator (workflow Live tunnel), termasuk trafik dari proses lain lewat VpnService dan lewat proxy. |
| **Sortir & filter lokasi + indikator memuat** | Daftar lokasi bisa diurutkan (provider terbanyak / nama A–Z / bawaan) dan difilter (semua / hanya negara / kota & wilayah); pilihan tersimpan antar-run. Progress bar tampil saat daftar lokasi & daftar node dimuat. |
| **Statistik harian/mingguan/bulanan** | Pemakaian direkam per hari (▼/▲ per sesi), lalu ditampilkan masing-masing di layarnya sendiri: total, jumlah sesi, grafik batang flat, dan rincian per periode (7 hari / 8 minggu / 6 bulan). |
| **Versi rooted (tethering transparan)** | Rilis juga menyediakan APK `UR-VPN-Rooted_<versi>_<abi>` untuk ponsel ber-root (Magisk/KernelSU): dengan akses root, trafik perangkat yang ditether diteruskan ke tunnel lewat aturan routing kernel (`ip rule` per subnet tether + SNAT ke alamat TUN + DNAT DNS tether), jadi PC cukup colok USB tethering tanpa mengatur proxy. Build rooted mengaktifkan mode ini secara default dan mengizinkan sendiri izin VPN; build biasa punya sakelarnya (nonaktif default). Aturan dibersihkan otomatis saat tunnel berhenti. |
| **Pengaturan per kategori** | Setiap kategori pengaturan (Kredensial, VPN & opsi, Proxy hotspot, Notifikasi, Riwayat IP, Tentang) dibuka di activity sendiri dari satu hub. |
| **Koneksi stabil** | Kebijakan "hindari IP lama" diputuskan sekali per koneksi (bukan tiap reconnect); I/O TUN dipisah ke antrean + thread sendiri; perpindahan Wi-Fi↔seluler langsung diberitahukan ke SDK; DNS diselesaikan di dalam tunnel tanpa menunggu handshake DoH (berdasarkan sesi live: fetch pertama 590 ms, 10/10 fetch berhasil, 0 putus); dan client sisa instalasi lama dibersihkan otomatis agar batas client paket tidak memutus koneksi. Diuji tiap push dengan sesi nyata di emulator (workflow Live tunnel). |
| **Ganti IP otomatis saat mati** | Jika IP exit yang terpilih mati atau tak bisa tersambung lagi padahal jaringan ponsel sehat, app otomatis memilih IP lain di negara yang sama (bisa dimatikan di Pengaturan VPN, aktif secara bawaan). Setiap pergantian otomatis juga muncul sebagai notifikasi kejadian. |
| **Notifikasi realtime terpadu** | Satu sistem notifikasi untuk semuanya: notifikasi status live + kejadian (tersambung + IP exit, terputus, galat, perangkat hotspot bergabung) dengan sakelar per jenis. Tunnel juga otomatis hidup kembali setelah reboot HP bila dibiarkan menyala. |
| Blokir iklan/tracker/malware | `SetBlockerEnabled` SDK (default on). |
| Tab URL (native) | Uji akses URL lewat tunnel langsung dari UI Java native: method GET/POST/…, header, body, respons lengkap. Fail-closed: tanpa tunnel, permintaan gagal dengan `tunnel_not_connected` — tidak pernah jatuh ke koneksi biasa. |
| Kredensial aman | Mode **token server** (API key di server Anda) atau **API key** (disimpan terenkripsi Android Keystore). Tidak ada kunci di source/APK, tidak masuk backup. |
| Ketahanan | Semua panggilan SDK dibungkus try/catch, pekerjaan di worker thread, semua permintaan URL lewat `UrlPolicy` (http(s) publik saja), crash log tanpa kredensial. |

## Struktur

```
urvpn-android/
├─ app/src/main/java/dev/urvpn/tunnel/
│  ├─ core/      TunnelController (orkestrator), TunnelSession (SDK), TunnelService (VpnService),
│  │             VpnTunBridge (TUN ⇄ sendPacket/receivePacket), VpnTunConfig (konfigurasi TUN SDK),
│  │             TetherIfaces (antarmuka hotspot/USB untuk proxy hotspot SDK),
│  │             Provisioner (API), TunnelHttp (HTTP/1.1 lewat socket tunnel), UrlPolicy,
│  │             FreshIpPolicy, ExitIpHistory, SecretStore (Keystore), Jwt, LocationEntry/ProviderEntry
│  ├─ ui/FetchFragment  tab URL native (uji akses URL lewat tunnel)
│  ├─ ui/        MainActivity, HomeFragment, LocationsFragment, FetchFragment, SettingsFragment
│  └─ UrVpnApp   crash handler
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
4. **Tab URL**: uji akses URL lewat tunnel (method, header, body, respons lengkap); IP exit tampil
di kartu utama.

### Tab URL (native)

Tab **URL** membangun permintaan HTTP/1.1 native lewat `TunnelHttp` di atas socket SDK: pilih
method, isi URL, header (`Nama: nilai` per baris), body (untuk POST/PUT/…), lalu **Kirim**.
Respons ditampilkan lengkap (status, waktu, header, body). Tombol **"Berapa IP exit saya?"**
meminta `https://api.ipify.org?format=json` lewat tunnel. Semua aturan keamanan URL
(`UrlPolicy`) berlaku juga di sini: hanya http(s) publik, alamat privat/loopback ditolak
(opsi di Pengaturan bila memang diperlukan), redirect dibatasi, body berbatas ukuran.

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
