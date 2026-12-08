package com.microsoft.xal.crypto;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;


import java.io.ByteArrayOutputStream;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;


public class Ecdsa {
    private static final String ANDROID_KEY_STORE = "AndroidKeyStore";
    private static final String ECDSA_SIGNATURE_NAME = "NONEwithECDSA";
    private static final String EC_ALGORITHM_NAME = "secp256r1";
    private static final String KEY_ALIAS_PREFIX = "xal_";

    static {
        ensureSc();
    }

    private KeyPair keyPair;
    private String uniqueId;

    static synchronized void ensureSc() {
        if (Security.getProvider("SC") != null) return;
        String n = "org.spongycastle.jce.provider.BouncyCastleProvider";
        ClassLoader[] cls = { com.prismarine.launcher.MinecraftLoader.direct,
                Thread.currentThread().getContextClassLoader(), Ecdsa.class.getClassLoader() };
        Throwable last = null;
        for (ClassLoader cl : cls) {
            if (cl == null) continue;
            try {
                Security.insertProviderAt((Provider) Class.forName(n, true, cl).getDeclaredConstructor().newInstance(), 1);
                if (Security.getProvider("SC") != null) return;
            } catch (Throwable t) { last = t; }
        }
        try { com.prismarine.launcher.Log.e("Ecdsa: provider SC gagal dipasang", last != null ? last : new IllegalStateException("provider SC tidak ada")); } catch (Throwable ignored) { }
    }

    private static SharedPreferences getCryptoPrefs(Context context) {
        boolean takeover = false;
        try {
            SharedPreferences sp = (context.getApplicationContext() != null ? context.getApplicationContext() : context).getSharedPreferences("feature_settings", 4);
            String json = sp.getString("settings_json", null);
            if (json != null) {
                org.json.JSONObject obj = new org.json.JSONObject(json);
                takeover = obj.optBoolean("launcherManagedMcLoginEnabled", false);
            }
        } catch (Throwable ignored) {}
        String name = takeover ? "org.prismarine.xal.crypto" : "com.microsoft.xal.crypto";
        return (context.getApplicationContext() != null ? context.getApplicationContext() : context).getSharedPreferences(name, 4);
   }

    public static Ecdsa restoreKeyAndId(Context context) throws ClassCastException, IllegalArgumentException, NoSuchProviderException, NoSuchAlgorithmException, InvalidKeySpecException {
        ensureSc();
        SharedPreferences sharedPreferences = getCryptoPrefs(context);
        if (!sharedPreferences.contains("id") || !sharedPreferences.contains("public") || !sharedPreferences.contains("private")) {
            SharedPreferences.Editor edit = sharedPreferences.edit();
            edit.clear();
            edit.apply();
            return null;
        }
        String string = sharedPreferences.getString("public", "");
        String string2 = sharedPreferences.getString("private", "");
        String string3 = sharedPreferences.getString("id", "");
        if (string.isEmpty() || string2.isEmpty() || string3.isEmpty()) {
            SharedPreferences.Editor edit2 = sharedPreferences.edit();
            edit2.clear();
            edit2.apply();
            return null;
        }
        byte[] bytesFromBase64String = getBytesFromBase64String(string);
        byte[] bytesFromBase64String2 = getBytesFromBase64String(string2);
        KeyFactory keyFactory = KeyFactory.getInstance("ECDSA", "SC");
        Ecdsa ecdsa = new Ecdsa();
        ecdsa.uniqueId = string3;
        ecdsa.keyPair = new KeyPair(keyFactory.generatePublic(new X509EncodedKeySpec(bytesFromBase64String)), keyFactory.generatePrivate(new PKCS8EncodedKeySpec(bytesFromBase64String2)));
        return ecdsa;
    }

    private static String getKeyAlias(String str) {
        return KEY_ALIAS_PREFIX + str;
    }

    private static String getBase64StringFromBytes(byte[] bArr) {
        return Base64.encodeToString(bArr, 0, bArr.length, 11);
    }

    private static byte[] getBytesFromBase64String(String str) throws IllegalArgumentException {
        return Base64.decode(str, 11);
    }

    public void generateKey(String str) throws NoSuchProviderException, NoSuchAlgorithmException, InvalidAlgorithmParameterException {
        ensureSc();
        KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("ECDSA", "SC");
        keyPairGenerator.initialize(new ECGenParameterSpec(EC_ALGORITHM_NAME));
        this.uniqueId = str;
        this.keyPair = keyPairGenerator.generateKeyPair();
    }

    public EccPubKey getPublicKey() {
        return new EccPubKey((ECPublicKey) this.keyPair.getPublic());
    }

    public String getUniqueId() {
        return this.uniqueId;
    }

    public boolean storeKeyPairAndId(Context context, String str) {
        SharedPreferences.Editor edit = getCryptoPrefs(context).edit();
        edit.putString("id", str);
        edit.putString("public", getBase64StringFromBytes(this.keyPair.getPublic().getEncoded()));
        edit.putString("private", getBase64StringFromBytes(this.keyPair.getPrivate().getEncoded()));
        return edit.commit();
    }

    public byte[] sign(byte[] bArr) throws NoSuchAlgorithmException, InvalidKeyException, SignatureException {
        Signature signature = Signature.getInstance(ECDSA_SIGNATURE_NAME);
        signature.initSign(this.keyPair.getPrivate());
        signature.update(bArr);
        return toP1363SignedBuffer(signature.sign());
    }

    public byte[] hashAndSign(byte[] bArr) throws NoSuchAlgorithmException, InvalidKeyException, SignatureException {
        ShaHasher shaHasher = new ShaHasher();
        shaHasher.AddBytes(bArr);
        return sign(shaHasher.SignHash());
    }

    private byte[] toP1363SignedBuffer(byte[] bArr) {
        byte b = bArr[3];
        int i = 4 + b + 1;
        int i2 = i + 1;
        byte b2 = bArr[i];
        ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
        writeAdjustedHalfOfAsn1ToP1363(bArr, 4, b, byteArrayOutputStream);
        writeAdjustedHalfOfAsn1ToP1363(bArr, i2, b2, byteArrayOutputStream);
        return byteArrayOutputStream.toByteArray();
    }

    private void writeAdjustedHalfOfAsn1ToP1363(byte[] bArr, int i, int i2, ByteArrayOutputStream byteArrayOutputStream) {
        if (i2 > 32) {
            byteArrayOutputStream.write(bArr, i + (i2 - 32), 32);
        } else if (i2 < 32) {
            int i3 = 32 - i2;
            byteArrayOutputStream.write(new byte[i3], 0, i3);
            byteArrayOutputStream.write(bArr, i, i2);
        } else {
            byteArrayOutputStream.write(bArr, i, i2);
        }
    }
}