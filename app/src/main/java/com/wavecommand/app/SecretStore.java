package com.wavecommand.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Cookie sesi terenkripsi AES/GCM dengan kunci Android Keystore, hanya di HP ini. */
final class SecretStore {
    private static final String ALIAS = "wave_command_cookie_key";
    private final SharedPreferences prefs;

    SecretStore(Context ctx) {
        prefs = ctx.getSharedPreferences("wave_secrets", Context.MODE_PRIVATE);
    }

    private SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) {
            return ((KeyStore.SecretKeyEntry) ks.getEntry(ALIAS, null)).getSecretKey();
        }
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return gen.generateKey();
    }

    void put(String id, String value) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(value.getBytes(StandardCharsets.UTF_8));
            prefs.edit()
                    .putString(id + "_iv", Base64.encodeToString(iv, Base64.NO_WRAP))
                    .putString(id + "_ct", Base64.encodeToString(ct, Base64.NO_WRAP))
                    .apply();
        } catch (Exception ignored) {
            // Gagal enkripsi = tidak disimpan sama sekali, tidak pernah plaintext.
        }
    }

    String get(String id) {
        try {
            String ivS = prefs.getString(id + "_iv", null);
            String ctS = prefs.getString(id + "_ct", null);
            if (ivS == null || ctS == null) return null;
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(),
                    new GCMParameterSpec(128, Base64.decode(ivS, Base64.NO_WRAP)));
            return new String(c.doFinal(Base64.decode(ctS, Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    boolean has(String id) {
        return prefs.contains(id + "_ct");
    }

    void remove(String id) {
        prefs.edit().remove(id + "_iv").remove(id + "_ct").apply();
    }
}
