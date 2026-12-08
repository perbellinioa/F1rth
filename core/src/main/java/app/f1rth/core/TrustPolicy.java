package app.f1rth.core;

import java.util.*;

/** Names and radio addresses are never authenticators. Only the Noise-proven key is trusted. */
public final class TrustPolicy {
    public enum Status { NEW, KNOWN_UNVERIFIED, VERIFIED, KEY_CHANGED }
    public static final class Contact {
        public final String key, name;
        public final boolean verified;
        public final List<String> addresses;
        public Contact(String key, String name, boolean verified, List<String> addresses) {
            Identity.parse(key);
            this.key = key; this.name = Identity.handle(name); this.verified = verified;
            this.addresses = Collections.unmodifiableList(new ArrayList<>(addresses));
        }
    }
    public static Status assess(byte[] remoteKey, String address, List<Contact> contacts) {
        String key = Identity.hex(remoteKey);
        Identity.parse(key);
        Contact known=byKey(remoteKey,contacts);
        // Full verified-key possession wins over unauthenticated locator history, even
        // when an address is reused. Names/locators can never grant verified status.
        if(known!=null && known.verified)return Status.VERIFIED;
        if(conflict(remoteKey,address,contacts)!=null)return Status.KEY_CHANGED;
        return known!=null ? Status.KNOWN_UNVERIFIED : Status.NEW;
    }
    public static Contact byKey(byte[] key, List<Contact> contacts) {
        String hex = Identity.hex(key);
        for (Contact c : contacts) if (c.key.equals(hex)) return c;
        return null;
    }
    public static Contact conflict(byte[] key,String address,List<Contact> contacts) {
        Contact known=byKey(key,contacts);
        if(known!=null && known.verified)return null;
        String hex=Identity.hex(key); Contact first=null;
        for(Contact c:contacts)if(c.addresses.contains(address) && !c.key.equals(hex)) {
            if(c.verified)return c;
            if(first==null)first=c;
        }
        return first;
    }
    public static final class Full extends IllegalStateException {
        public Full() { super("All 64 remembered identities are verified. Review contacts before remembering another."); }
    }
    /** LRU order is oldest first. Never evict a verified identity implicitly. */
    public static List<Contact> remember(List<Contact> records,byte[] key,String handle,String address,boolean verified) {
        if(assess(key,address,records)==Status.KEY_CHANGED)throw new IllegalStateException("Identity changed; review the conflicting contact first");
        Contact previous=byKey(key,records); List<Contact> result=new ArrayList<>(records);
        if(previous==null && result.size()>=64) {
            Contact victim=null; for(Contact c:result)if(!c.verified) { victim=c; break; }
            if(victim==null)throw new Full(); result.remove(victim);
        }
        List<String> addresses=previous==null ? new ArrayList<>() : new ArrayList<>(previous.addresses);
        addresses.remove(address); addresses.add(address); while(addresses.size()>4)addresses.remove(0);
        result.removeIf(c -> c.key.equals(Identity.hex(key)));
        result.add(new Contact(Identity.hex(key),previous!=null && previous.verified ? previous.name : handle,
                verified || previous!=null && previous.verified,addresses));
        return result;
    }
    private TrustPolicy() { }
}
