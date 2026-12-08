package app.f1rth;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import app.f1rth.core.Identity;
import app.f1rth.core.PqIdentity;
import app.f1rth.core.TrustPolicy;
import org.json.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import java.security.KeyStore;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** One authenticated, Android-Keystore-encrypted local identity/contact document. No backups. */
final class IdentityStore {
    private static final String ALIAS = "f1rth.identity.wrap.v3";
    private final SharedPreferences preferences;
    IdentityStore(Context context) throws Exception {
        preferences = context.getSharedPreferences("identity-v3", Context.MODE_PRIVATE);
        if (!preferences.contains("sealed")) {
            byte[] privateKey = PqIdentity.generate();
            try {
                JSONObject initial = new JSONObject();
                initial.put("key", Identity.hex(privateKey));
                byte[] nickname = new byte[2]; new java.security.SecureRandom().nextBytes(nickname);
                initial.put("handle", "willow-" + Identity.hex(nickname)); initial.put("contacts", new JSONArray());
                save(initial);
            } finally { Arrays.fill(privateKey, (byte) 0); }
        }
        // Fail closed on inaccessible/corrupt data; never silently replace an existing identity.
        JSONObject data = load(); byte[] check=PqIdentity.parse(data.getString("key")); Arrays.fill(check,(byte)0); contacts();
    }
    private SecretKey wrappingKey(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        if (!store.containsAlias(ALIAS)) {
            if (!create) throw new IllegalStateException("Identity encryption key is unavailable");
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            return generator.generateKey();
        }
        return (SecretKey) store.getKey(ALIAS, null);
    }
    private JSONObject load() throws Exception {
        byte[] bytes = Base64.decode(preferences.getString("sealed", ""), Base64.NO_WRAP);
        if (bytes.length < 28 || bytes.length > 65536) throw new IllegalStateException("Invalid identity storage");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey(false), new GCMParameterSpec(128, bytes, 0, 12));
        cipher.updateAAD(ALIAS.getBytes(StandardCharsets.US_ASCII));
        byte[] plain = cipher.doFinal(bytes, 12, bytes.length-12);
        try { return new JSONObject(new String(plain, StandardCharsets.UTF_8)); }
        finally { Arrays.fill(plain, (byte) 0); }
    }
    private void save(JSONObject data) throws Exception {
        byte[] plain = data.toString().getBytes(StandardCharsets.UTF_8);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, wrappingKey(!preferences.contains("sealed")));
            cipher.updateAAD(ALIAS.getBytes(StandardCharsets.US_ASCII));
            byte[] sealed = cipher.doFinal(plain), iv = cipher.getIV(), result = new byte[iv.length+sealed.length];
            if (iv.length != 12) throw new IllegalStateException("Unexpected identity nonce");
            System.arraycopy(iv, 0, result, 0, 12); System.arraycopy(sealed, 0, result, 12, sealed.length);
            if (!preferences.edit().putString("sealed", Base64.encodeToString(result, Base64.NO_WRAP)).commit())
                throw new IllegalStateException("Could not save identity");
        } finally { Arrays.fill(plain, (byte) 0); }
    }
    synchronized byte[] privateKey() throws Exception { return PqIdentity.parse(load().getString("key")); }
    synchronized String handle() throws Exception { return Identity.handle(load().getString("handle")); }
    synchronized void setHandle(String name) throws Exception {
        JSONObject data = load(); data.put("handle", Identity.handle(name)); save(data);
    }
    synchronized List<TrustPolicy.Contact> contacts() throws Exception {
        JSONArray records = load().getJSONArray("contacts");
        if (records.length() > 64) throw new IllegalStateException("Invalid contact count");
        List<TrustPolicy.Contact> contacts = new ArrayList<>();
        for (int i = 0; i < records.length(); i++) {
            JSONObject c = records.getJSONObject(i); JSONArray locations = c.getJSONArray("addresses");
            if (locations.length() > 4) throw new IllegalStateException("Invalid locator count");
            List<String> addresses = new ArrayList<>();
            for (int j = 0; j < locations.length(); j++) addresses.add(locations.getString(j));
            contacts.add(new TrustPolicy.Contact(c.getString("key"), c.getString("name"), c.getBoolean("verified"), addresses));
        }
        return contacts;
    }
    synchronized TrustPolicy.Status assess(byte[] key, String address) throws Exception { return TrustPolicy.assess(key, address, contacts()); }
    synchronized TrustPolicy.Contact conflict(byte[] key,String address) throws Exception { return TrustPolicy.conflict(key,address,contacts()); }
    synchronized String trustedName(byte[] key) throws Exception {
        TrustPolicy.Contact c = TrustPolicy.byKey(key, contacts()); return c != null && c.verified ? c.name : null;
    }
    synchronized void remember(byte[] key, String handle, String address, boolean verified) throws Exception {
        List<TrustPolicy.Contact> records=TrustPolicy.remember(contacts(),key,handle,address,verified);
        JSONArray result=new JSONArray(); for(TrustPolicy.Contact c:records)result.put(json(c));
        JSONObject data=load(); data.put("contacts",result); save(data);
    }
    private JSONObject json(TrustPolicy.Contact c) throws JSONException {
        return new JSONObject().put("key", c.key).put("name", c.name).put("verified", c.verified).put("addresses", new JSONArray(c.addresses));
    }
    synchronized void forget(String key) throws Exception {
        JSONArray result = new JSONArray();
        for (TrustPolicy.Contact c : contacts()) if (!c.key.equals(key)) result.put(json(c));
        JSONObject data = load(); data.put("contacts", result); save(data);
    }
}
