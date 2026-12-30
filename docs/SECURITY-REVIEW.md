# Tinjauan keamanan & privasi URnetwork (ur.io)

Tanggal tinjauan: 2026-12-29. Sumber: halaman ur.io (`/zh/docs/free-vpn`, beranda), dokumen kontrak
SDK di repositori terbuka `github.com/urnetwork` (`sdk`, `connect`, `examples`), dan uji langsung
API `api.bringyour.com` dengan API key milik Anda. **Ini bukan audit kode:** saya membaca dokumen
dan struktur API, bukan memeriksa setiap baris SDK.

## Apa itu URnetwork

- Layanan VPN terdesentralisasi dari **BringYour, Inc.** (San Francisco, AS). Trafik keluar lewat
  *provider* yang dijalankan komunitas (perangkat pengguna lain), bukan server perusahaan.
- Plan gratis 30 GiB/hari (reset 00:00 UTC); UR Pro $5/bulan untuk 10 TiB/bulan + fitur tambahan.
- Aplikasi, SDK, protokol `connect`, server, dan proxy **open source** (MPL-2.0); aplikasi
  Android-nya dibangun ulang oleh F-Droid dari source.

## Yang mereka klaim (dan yang bisa saya konfirmasi)

| Klaim | Status |
|---|---|
| Tidak mencatat situs, isi, atau query DNS | Klaim di situs & dokumen; **tidak dapat saya verifikasi** secara independen. |
| Log layanan 7 hari, IP dihapus, ID akun/perangkat diganti hash berkunci | Klaim; konsisten dengan model "split trust". |
| Metadata yang tetap ada: akun, provider yang dipakai, jumlah byte, waktu | Dinyatakan terbuka di beranda — wajar untuk billing/kuota. |
| Enkripsi: HTTPS + *sealed session* post-quantum ke provider + kanal TLS 1.3/QUIC; ECH | Konsisten dengan SDK: `PerformanceProfile.PostQuantumEncryption` (default aktif), dan dalam kode `AllowDirect` "mengekspos IP asli ke provider". |
| Audit Cure53 Nov 2026, 9 temuan, semua diperbaiki | Klaim di situs; laporan audit **belum saya baca**. |
| Provider exit tidak melihat IP Anda (mode relay) | Dinyatakan; **pengecualian** juga dinyatakan: mode *direct* membuat provider bisa melihat IP. |

## Risiko yang perlu Anda pahami

1. **Exit = perangkat orang lain.** Berbeda dari VPN komersial, node exit Anda adalah komputer/
   ponsel relawan. Mereka bisa melihat **tujuan** trafik Anda (domain/IP tujuan) dan, untuk situs
   HTTP biasa, isinya. Untuk HTTPS, isi tetap terlindungi TLS situs. Jangan menganggap exit sebagai
   tepercaya; yang membuatnya aman adalah lapisan enkripsi + HTTPS.
2. **Mode direct membocorkan IP asli.** Situs dan SDK menyebutnya secara eksplisit. Aplikasi resmi
   punya "seal"; ekstensi browser/web app/proxy endpoint **tidak** punya sealed session.
3. **Berbagi koneksi (sharing).** Aplikasi resmi punya sakelar berbagi (default mati). Ini berarti
   perangkat Anda bisa menjadi exit untuk orang lain jika diaktifkan.
4. **Yurisdiksi AS** (BringYour, Inc.). Mereka menyediakan warrant canary & laporan transparansi,
   tetapi tetap tunduk hukum AS.
5. **API key `urn_…` = kredensial root network Anda.** Dokumen resmi: siapa pun yang memegangnya
   dapat membuat/menghapus client dan mengubah cap untuk seluruh network; **jangan pernah ditanam
   di aplikasi**. Uji saya: key Anda dapat membuat & menghapus client, serta mendaftar seluruh
   API key network. Karena key ini pernah dikirim lewat chat, **sebaiknya dibuat key baru dan key
   lama di-revoke** (`POST /account/api-key/remove`).
6. **Jaringan gratis ≠ fitur lengkap.** Unique exit IP dan exit residential ditolak dengan
   `upgrade_required` pada network Anda (terverifikasi).

## Kesimpulan

- **Untuk privasi sehari-hari (menyembunyikan IP dari situs, menghindari ISP/local network melihat
  tujuan): cukup aman asalkan** (a) mode *direct* mati, (b) enkripsi post-quantum aktif, (c) Anda
  tidak memakai sharing. Semua tiga **dipaksa** oleh aplikasi di repositori ini.
- **Untuk data sensitif**: tetap andalkan HTTPS situs; VPN melindungi *jalur*, bukan isi di ujung.
- **Untuk anonimitas kuat**: exit komunitas + metadata akun (byte, waktu, provider) membuat ini
  bukan pengganti Tor.
- Yang **tidak** saya lakukan: audit kode SDK/`connect`, verifikasi laporan Cure53, uji forensik
  log server. Jika kebutuhan Anda kritis, minta audit independen.

## Cara aplikasi ini menjawab risiko tersebut

| Risiko | Tindakan di app |
|---|---|
| Sharing | `NewDeviceLocalWithDefaults(..., enableRpc=false)`; `SetProvideMode(None)`, `SetProvidePaused(true)`, `SetProvideExtender(false)`, hotspot proxy off; diverifikasi setiap detik (`verifySafety`) — gagal → koneksi dimatikan. |
| Direct / IP asli bocor | `PerformanceProfile.AllowDirect = false` selalu; diverifikasi. |
| Enkripsi | `PostQuantumEncryption = true` selalu. |
| Kunci di APK | Tidak ada kunci di source/APK. Mode token server (disarankan) menyimpan key di server Anda; mode API key menyimpannya terenkripsi Android Keystore setelah dimasukkan manual. |
| Fetch URL disalahgunakan | Semua permintaan lewat `UrlPolicy`: hanya http(s) publik, alamat privat/loopback/metadata ditolak, redirect dibatasi, body berbatas; *fail-closed* tanpa tunnel. Tidak ada WebView/JS di aplikasi. |
| Loop TUN (self-routing) | Trafik app ini sendiri dikeluarkan dari TUN (`addDisallowedApplication`, kedua varian build), sehingga koneksi SDK ke jaringan URnetwork tidak pernah berputar masuk kembali ke antarmuka VPN. |
| Kebocoran IPv6 | TUN membawa alamat + rute v6 (SDK menangani AAAA: bila tak ada exit v6, jawaban AAAA kosong agar app tidak blackhole) — tidak ada jalur bocor melewati VPN saat TUN aktif. |
| Jaringan lokal terekspos | Daftar eksklusi resmi SDK (RFC1918, 100.64/10, link-local, multicast): router/printer/cast tetap langsung — keputusan desain SDK yang sama di semua app URnetwork. |
| Backup membawa rahasia | `allowBackup=false` + aturan eksklusi untuk prefs/file/database. |
