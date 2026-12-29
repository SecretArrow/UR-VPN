package dev.urvpn.tunnel.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.util.Base64;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Secrets at rest (the API key, the client JWT, the token-server session), encrypted with a key
 * that lives in the Android Keystore and never leaves the device. Nothing secret is ever written
 * in plain text, logged, or backed up.
 */
public final class SecretStore {
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String ALIAS = "urvpn_secrets_v1";
    private static final String PREFS = "urvpn_secrets";

    public static final String API_KEY = "api_key";
    public static final String CLIENT_JWT = "client_jwt";
    public static final String SESSION = "token_session";
    public static final String API_KEYS = "api_keys";

    private final SharedPreferences prefs;

    public SecretStore(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static SecretStore get(Context c) {
        return new SecretStore(c);
    }

    /** Returns null when absent or unreadable (a new device, a reset keystore, corruption). */
    public String get(String name) {
        String blob = prefs.getString(name, null);
        if (blob == null || blob.isEmpty()) return null;
        try {
            byte[] all = Base64.getDecoder().decode(blob);
            if (all.length < 13) return null;
            int ivLen = ByteBuffer.wrap(all, 0, 4).getInt();
            if (ivLen <= 0 || ivLen > 64 || 4 + ivLen >= all.length) return null;
            byte[] iv = new byte[ivLen];
            byte[] ct = new byte[all.length - 4 - ivLen];
            System.arraycopy(all, 4, iv, 0, ivLen);
            System.arraycopy(all, 4 + ivLen, ct, 0, ct.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            byte[] plain = cipher.doFinal(ct);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    /** Returns false when the keystore is unavailable; the secret is then not stored at all. */
    public boolean put(String name, String value) {
        if (value == null || value.isEmpty()) return remove(name);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = cipher.getIV();
            byte[] ct = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            ByteBuffer b = ByteBuffer.allocate(4 + iv.length + ct.length);
            b.putInt(iv.length);
            b.put(iv);
            b.put(ct);
            prefs.edit().putString(name, Base64.getEncoder().encodeToString(b.array())).apply();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean remove(String name) {
        prefs.edit().remove(name).apply();
        return true;
    }

    public boolean has(String name) {
        String v = get(name);
        return v != null && !v.isEmpty();
    }

    public void clearAll() {
        prefs.edit().clear().apply();
    }

    private SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        SecretKey existing = (SecretKey) ks.getKey(ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build());
        return gen.generateKey();
    }
}
