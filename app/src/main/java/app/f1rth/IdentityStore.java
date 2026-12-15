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
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.security.KeyStore;
import java.util.*;

/**
 * One authenticated, Android-Keystore-encrypted local identity/contact document. No backups.
 * Uses an atomic temp-file + fsync + rename commit boundary so a failed write never leaks into
 * subsequent reads, and a single process-wide lock/owner so service recreation cannot overlap.
 * Public metadata (handle + remembered public-key contacts) is cached in an immutable volatile
 * {@link Snapshot}; private key bytes are never cached in the snapshot.
 */
final class IdentityStore {
    private static final String ALIAS = "f1rth.identity.wrap.v3";
    private static final String FILE_NAME = "identity-v3.sealed";
    private static final Object FILE_LOCK = new Object();
    private static IdentityStore shared;

    static final class Snapshot {
        final String handle;
        final List<TrustPolicy.Contact> contacts;

        Snapshot(String handle, List<TrustPolicy.Contact> contacts) {
            this.handle = handle;
            this.contacts = Collections.unmodifiableList(new ArrayList<>(contacts));
        }
    }

    private final File file;
    private volatile Snapshot snapshot;

    /** Process-wide single owner for production service use. */
    static IdentityStore openShared(Context context) throws Exception {
        synchronized (FILE_LOCK) {
            if (shared == null) {
                shared = new IdentityStore(context.getApplicationContext());
            }
            return shared;
        }
    }

    IdentityStore(Context context) throws Exception {
        Context app = context.getApplicationContext();
        file = new File(app.getFilesDir(), FILE_NAME);
        synchronized (FILE_LOCK) {
            if (!file.exists()) {
                // One-time transparent migration from legacy SharedPreferences storage if present.
                SharedPreferences legacy = app.getSharedPreferences("identity-v3", Context.MODE_PRIVATE);
                if (legacy.contains("sealed")) {
                    byte[] raw = Base64.decode(legacy.getString("sealed", ""), Base64.NO_WRAP);
                    writeAtomic(raw);
                    legacy.edit().remove("sealed").commit();
                } else {
                    // Fail closed if the Keystore wrapping key already exists while storage is missing:
                    // never silently rotate an existing identity on deleted/unreadable storage.
                    if (hasWrappingKey()) {
                        throw new IllegalStateException("Identity storage is missing while its encryption key exists");
                    }
                    byte[] privateKey = PqIdentity.generate();
                    try {
                        JSONObject initial = new JSONObject();
                        initial.put("key", Identity.hex(privateKey));
                        byte[] nickname = new byte[2];
                        new java.security.SecureRandom().nextBytes(nickname);
                        initial.put("handle", "willow-" + Identity.hex(nickname));
                        initial.put("contacts", new JSONArray());
                        save(initial, true);
                    } finally {
                        Arrays.fill(privateKey, (byte) 0);
                    }
                }
            }
            // Fail closed on inaccessible/corrupt data; never silently replace an existing identity.
            JSONObject data = load();
            byte[] check = PqIdentity.parse(data.getString("key"));
            Arrays.fill(check, (byte) 0);
            snapshot = new Snapshot(Identity.handle(data.getString("handle")), parseContacts(data));
        }
    }

    private static boolean hasWrappingKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        return store.containsAlias(ALIAS);
    }

    private SecretKey wrappingKey(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            if (!create) throw new IllegalStateException("Identity encryption key is unavailable");
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            return generator.generateKey();
        }
        return (SecretKey) store.getKey(ALIAS, null);
    }

    private JSONObject load() throws Exception {
        byte[] bytes = Files.readAllBytes(file.toPath());
        if (bytes.length < 28 || bytes.length > 65536) throw new IllegalStateException("Invalid identity storage");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey(false), new GCMParameterSpec(128, bytes, 0, 12));
        cipher.updateAAD(ALIAS.getBytes(StandardCharsets.US_ASCII));
        byte[] plain = cipher.doFinal(bytes, 12, bytes.length - 12);
        try {
            return new JSONObject(new String(plain, StandardCharsets.UTF_8));
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    private void save(JSONObject data, boolean createKey) throws Exception {
        byte[] plain = data.toString().getBytes(StandardCharsets.UTF_8);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, wrappingKey(createKey));
            cipher.updateAAD(ALIAS.getBytes(StandardCharsets.US_ASCII));
            byte[] sealed = cipher.doFinal(plain);
            byte[] iv = cipher.getIV();
            if (iv.length != 12) throw new IllegalStateException("Unexpected identity nonce");
            byte[] result = new byte[iv.length + sealed.length];
            System.arraycopy(iv, 0, result, 0, 12);
            System.arraycopy(sealed, 0, result, 12, sealed.length);
            writeAtomic(result);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    private void writeAtomic(byte[] bytes) throws IOException {
        File tmp = new File(file.getParentFile(), FILE_NAME + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(bytes);
            out.flush();
            out.getFD().sync();
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
        if (!tmp.renameTo(file)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("Atomic identity rename failed");
        }
        // Sync the parent directory so the rename survives sudden power loss.
        try (FileChannel dir = FileChannel.open(file.getParentFile().toPath(), StandardOpenOption.READ)) {
            dir.force(true);
        }
    }

    private static List<TrustPolicy.Contact> parseContacts(JSONObject data) throws Exception {
        JSONArray records = data.getJSONArray("contacts");
        if (records.length() > 64) throw new IllegalStateException("Invalid contact count");
        List<TrustPolicy.Contact> contacts = new ArrayList<>(records.length());
        for (int i = 0; i < records.length(); i++) {
            JSONObject c = records.getJSONObject(i);
            JSONArray locations = c.getJSONArray("addresses");
            if (locations.length() > 4) throw new IllegalStateException("Invalid locator count");
            List<String> addresses = new ArrayList<>(locations.length());
            for (int j = 0; j < locations.length(); j++) addresses.add(locations.getString(j));
            contacts.add(new TrustPolicy.Contact(c.getString("key"), c.getString("name"), c.getBoolean("verified"), addresses));
        }
        return contacts;
    }

    /** Lock-free, zero-I/O immutable snapshot of handle and remembered public-key contacts. */
    Snapshot snapshot() { return snapshot; }

    /** Decrypts private identity bytes on demand; call only from a background thread and zeroize after use. */
    byte[] privateKey() throws Exception {
        synchronized (FILE_LOCK) { return PqIdentity.parse(load().getString("key")); }
    }

    String handle() { return snapshot.handle; }

    List<TrustPolicy.Contact> contacts() { return snapshot.contacts; }

    TrustPolicy.Status assess(byte[] key, String address) { return TrustPolicy.assess(key, address, snapshot.contacts); }

    TrustPolicy.Contact conflict(byte[] key, String address) { return TrustPolicy.conflict(key, address, snapshot.contacts); }

    String trustedName(byte[] key) {
        TrustPolicy.Contact c = TrustPolicy.byKey(key, snapshot.contacts);
        return c != null && c.verified ? c.name : null;
    }

    void setHandle(String name) throws Exception {
        synchronized (FILE_LOCK) {
            String clean = Identity.handle(name);
            if (clean.equals(snapshot.handle)) return;
            JSONObject data = load();
            data.put("handle", clean);
            save(data, false);
            snapshot = new Snapshot(clean, snapshot.contacts);
        }
    }

    void remember(byte[] key, String handle, String address, boolean verified) throws Exception {
        remember(key, handle, address, verified, false);
    }

    /**
     * When {@code requireAlreadyVerified} is true (auto-approved reconnect), atomically verifies
     * that the contact is still verified in storage so a concurrent Forget cannot be silently undone.
     */
    void remember(byte[] key, String handle, String address, boolean verified, boolean requireAlreadyVerified) throws Exception {
        synchronized (FILE_LOCK) {
            if (requireAlreadyVerified) {
                TrustPolicy.Contact existing = TrustPolicy.byKey(key, snapshot.contacts);
                if (existing == null || !existing.verified) {
                    throw new IllegalStateException("Remembered verified contact was removed before session completed");
                }
            }
            List<TrustPolicy.Contact> records = TrustPolicy.remember(snapshot.contacts, key, handle, address, verified);
            JSONArray result = new JSONArray();
            for (TrustPolicy.Contact c : records) result.put(json(c));
            JSONObject data = load();
            data.put("contacts", result);
            save(data, false);
            snapshot = new Snapshot(snapshot.handle, records);
        }
    }

    void forget(String key) throws Exception {
        synchronized (FILE_LOCK) {
            List<TrustPolicy.Contact> updated = new ArrayList<>(snapshot.contacts.size());
            JSONArray result = new JSONArray();
            for (TrustPolicy.Contact c : snapshot.contacts) {
                if (!c.key.equals(key)) {
                    updated.add(c);
                    result.put(json(c));
                }
            }
            JSONObject data = load();
            data.put("contacts", result);
            save(data, false);
            snapshot = new Snapshot(snapshot.handle, updated);
        }
    }

    private static JSONObject json(TrustPolicy.Contact c) throws JSONException {
        return new JSONObject()
                .put("key", c.key)
                .put("name", c.name)
                .put("verified", c.verified)
                .put("addresses", new JSONArray(c.addresses));
    }
}
