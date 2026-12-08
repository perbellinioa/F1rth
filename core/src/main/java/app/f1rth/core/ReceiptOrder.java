package app.f1rth.core;

import java.util.*;

/** Short callback-order barrier, not an I/O queue. An early ACK must follow the Sent callback. */
public final class ReceiptOrder {
    private final Set<Long> sent=new HashSet<>();
    private final Map<Long,Runnable> early=new HashMap<>();
    public synchronized void sent(long id,Runnable announce) {
        if(id<=0 || sent.contains(id))throw new IllegalStateException("Invalid Sent callback");
        announce.run();
        Runnable deliver=early.remove(id);
        if(deliver!=null)deliver.run(); else sent.add(id);
        bounded();
    }
    public synchronized void acknowledged(long id,Runnable deliver) {
        if(id<=0 || early.containsKey(id))throw new IllegalStateException("Invalid delivery callback");
        if(sent.remove(id))deliver.run(); else early.put(id,deliver);
        bounded();
    }
    private void bounded() { if(sent.size()+early.size()>32)throw new IllegalStateException("Too many pending receipts"); }
    public synchronized void clear() { sent.clear(); early.clear(); }
}
